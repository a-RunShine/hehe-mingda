package edu.swun.aci.app.probe

import edu.swun.aci.app.data.DutyBlocker
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.signer.SessionLossReason

/**
 * 阻塞项 -> 用户看到的「怎么了 + 怎么办」。
 *
 * 为什么从 [DutyStatusEngine] 里搬出来：判定（心跳边界、优先级、排程证据）因**逻辑 bug**
 * 而改，文案因**产品措辞**而改，两者的变更理由不同、审查者也不同。放在一个 600 行的
 * object 里时，改一个标点也要先读懂判定顺序。搬成同包的纯函数表之后：
 *  - [DutyStatusEngine.evaluate] 只依赖「哪种 kind -> 哪个动作」；
 *  - 文案的完整性（每种 kind 都有原因、步骤非空）能被独立的小测试钉住。
 *
 * 这一层**不做任何判断**：它只把已经定好的 [DutyBlocker] 翻译成人话，不看时钟、不看账本。
 */
object DutyGuidanceCatalog {

    /** 阻塞项 -> 引导。同一种 kind 的措辞只在这里写一次。 */
    fun guidanceFor(blocker: DutyBlocker): DutyGuidance = when (blocker.kind) {
        DutyBlockerKind.EXACT_ALARM_DENIED -> DutyGuidance(
            cause = "系统没有允许本应用使用精确闹钟，到点不会被唤醒。",
            steps = listOf(
                "打开系统「设置 -> 应用 -> 本应用 -> 闹钟和提醒」。",
                "允许「闹钟和提醒」后回到本应用：重新打开这一页会自动校验并补排闹钟。",
                "如果系统里找不到这一项，请检查是否被「省电模式」整体限制。",
            ),
            action = DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS,
        )
        DutyBlockerKind.SESSION_EXPIRED -> sessionExpiredGuidance(
            SessionLossReason.fromWire(blocker.sessionLossReason),
        )
        DutyBlockerKind.RUSHI_BLOCKED -> DutyGuidance(
            cause = "教务前置的动态防护没有通过，接口请求被拦下。",
            steps = listOf(
                "点下面的按钮打开教务首页，让页面自己重新完成一次握手。",
                "回到本应用后重新打开这一页，会自动再校验一次。",
                "若仍失败，请等几分钟再试（连续快速握手会被判为异常）。",
            ),
            action = DutyRemediationAction.OPEN_JWC_HOME,
        )
        DutyBlockerKind.SYNC_FAILED -> DutyGuidance(
            cause = "上一次同步没有成功，本地课表可能不是最新的。",
            steps = listOf(
                "确认手机能正常打开教务网站（校园网 / 流量切换试一次）。",
                "点卡片上的「立即重试同步」立刻重试一次。",
                "仍失败时，下一次早间同步会自动再试。",
            ),
            action = DutyRemediationAction.RETRY_SYNC_NOW,
        )
        DutyBlockerKind.SERVICE_START_REFUSED -> DutyGuidance(
            cause = "系统拒绝从后台启动值守服务（常见于厂商的后台限制）。",
            steps = listOf(
                "打开系统「设置 -> 应用 -> 本应用 -> 应用详情」。",
                "允许「自启动」「后台运行」，并把电池策略设为「不限制」。",
                "回到本应用后重新打开这一页，会重新校验并补排。",
            ),
            action = DutyRemediationAction.OPEN_APP_DETAILS_AUTOSTART,
        )
        DutyBlockerKind.PROBE_STALLED -> DutyGuidance(
            cause = "值守进程还在，但心跳停了：某一轮探测没有返回，不能再显示健康的轮询。",
            steps = listOf(
                "先关掉这一页上的自动值守总开关，再重新打开。卡住的这一轮不会自己继续。",
            ),
            action = null,
        )
        DutyBlockerKind.SERVICE_INTERRUPTED -> DutyGuidance(
            cause = "当前可签时段内值守没有在运行：服务没被拉起，或心跳已经停了。",
            steps = listOf(
                "点下面的「立即开始值守」，马上把本时段的值守拉起来（不用等下一次闹钟）。",
                "如果反复中断，到「设置 -> 应用 -> 本应用 -> 应用详情」允许「自启动」与「后台运行」。",
                "把电池策略设为「不限制」，并关闭「省电模式」。",
            ),
            action = DutyRemediationAction.START_WINDOW_DUTY_NOW,
        )
        DutyBlockerKind.CORRUPT_STATE -> DutyGuidance(
            cause = "本地状态文件损坏，值守无法相信任何一条读数。",
            steps = listOf(
                "先看下面的细节确认是哪个文件坏了。",
                "在系统设置里清除本应用数据，然后重新登录并保存凭据。",
                "清除数据会丢掉已签记忆，请确认当前没有窗口正在进行。",
            ),
            action = DutyRemediationAction.VIEW_CORRUPT_DETAIL,
        )
    }

    /**
     * 会话类阻塞项的引导：**原因不同，处置完全不同**（CODING_STANDARDS 第 2 条）。
     *
     * [reason] 为 null 的语义在这里被**明确**下来：那是旧版本写下的账本，原因已经丢失。
     * 旧账本无法自证「等下一轮就会好」，所以按「必须人来处理」处置 —— 与
     * [DutyStatusEngine.decideForegroundEntryAction] 里「null 也算需要人来处理」同口径。
     * 两边如果一边说「等下一轮」一边说「必须人工」，用户会同时看到两个互相矛盾的处置。
     */
    fun sessionExpiredGuidance(reason: SessionLossReason?): DutyGuidance = when (reason) {
        SessionLossReason.NO_CREDENTIAL -> DutyGuidance(
            cause = "业务会话失效，而本机还没有保存过凭据。",
            steps = listOf(
                "打开「凭据与自动重登」设置页。",
                "填写并加密保存一份教务账密。",
                "保存后自动重登会立即启用，下一次同步就会用上。",
            ),
            action = DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS,
        )
        SessionLossReason.AUTO_RELOGIN_OFF -> DutyGuidance(
            cause = "业务会话失效，而「自动重登」开关是关的。",
            steps = listOf(
                "打开「凭据与自动重登」设置页。",
                "确认已保存凭据，并打开「自动重登」开关。",
                "回到本应用后重新打开这一页，会自动重试一次。",
            ),
            action = DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS,
        )
        SessionLossReason.CREDENTIAL_CORRUPT -> DutyGuidance(
            cause = "本地加密凭据解不开（换了手机或系统密钥失效），废密文已被清除。",
            steps = listOf(
                "打开「凭据与自动重登」设置页。",
                "重新填写并保存一次教务账密。",
                "这不是密码错误，保存后即可恢复。",
            ),
            action = DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS,
        )
        SessionLossReason.CRED_REJECTED -> DutyGuidance(
            cause = "CAS 拒绝了这次登录或要求人机校验。",
            steps = listOf(
                "打开登录页人工完成一次登录。",
                "本地凭据已保留，本轮只提交了 1 次。",
            ),
            action = DutyRemediationAction.OPEN_LOGIN_WEBVIEW,
        )
        SessionLossReason.COOKIE_RESIDUAL -> DutyGuidance(
            cause = "认证票据没有清干净，继续提交会形成死循环，本轮已主动中止。",
            steps = listOf(
                "打开登录页人工完成一次登录（会重建干净的业务会话）。",
                "回到本应用后重新打开这一页，会自动重试一次。",
            ),
            action = DutyRemediationAction.OPEN_LOGIN_WEBVIEW,
        )
        // 旧账本：原因已经丢了，不能自证「等下一轮就会好」，按必须人工处置。
        null -> DutyGuidance(
            cause = "业务会话失效，但账本里没有记录失败原因（旧版本写入的账本）。",
            steps = listOf(
                "打开登录页人工完成一次登录（可能需要滑块或验证码）。",
                "登录成功后回到本应用，状态会自动恢复正常。",
                "如果反复出现，请重新保存一次本机凭据。",
            ),
            action = DutyRemediationAction.OPEN_LOGIN_WEBVIEW,
        )
        // 瞬时原因（弱网 / 预算用尽）：没有哪个设置页能解决，等下一轮即可。
        SessionLossReason.TRANSIENT -> DutyGuidance(
            cause = "这次同步遇到的是瞬时故障（弱网或本轮预算用尽）。",
            steps = listOf(
                "确认网络可用。",
                "稍等一会儿，下一轮会自动重试。",
            ),
            action = null,
        )
    }
}
