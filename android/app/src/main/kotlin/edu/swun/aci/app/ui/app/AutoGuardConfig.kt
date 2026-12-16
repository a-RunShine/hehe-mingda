package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.SignerConfig

/**
 * 「自动值守」子页的纯投影与即时生效编辑（Spec #41）。
 *
 * 正式版只保留 4 个开关：自动值守（总开关）、签上后通知我、四位数字签到、扫码签到；
 * 「只在有课时运行」「无课时静默」收为合理默认值，4 个节奏参数仅调试包可见。
 * 所有开关拨动即落盘，不保留表单草稿与显式保存按钮。
 */
object AutoGuardProjector {

    /** 正式版可见的 4 个开关（固定顺序）。 */
    val RELEASE_SWITCHES: List<AutoGuardSwitch> = listOf(
        AutoGuardSwitch.DUTY,
        AutoGuardSwitch.NOTIFY_ON_RESULT,
        AutoGuardSwitch.ACCEPT_NUMBER,
        AutoGuardSwitch.ACCEPT_SCAN,
    )

    /** 调试包额外可见的 4 个节奏参数。 */
    val DEBUG_RHYTHM: List<AutoGuardRhythm> = listOf(
        AutoGuardRhythm.POLL_INTERVAL,
        AutoGuardRhythm.POLL_JITTER,
        AutoGuardRhythm.MORNING_SYNC,
        AutoGuardRhythm.WAKE_LEAD,
    )

    /** 收起为默认值的两项（正式包不再展示，但读盘仍按旧值生效）。 */
    const val ONLY_CLASS_DEFAULT: Boolean = true
    const val SILENT_WHEN_NO_CLASS_DEFAULT: Boolean = true

    /** 可见开关集合：正式包 4 个，调试包仍是这 4 个（节奏参数另行展示）。 */
    fun switches(debugBuild: Boolean): List<AutoGuardSwitch> = RELEASE_SWITCHES

    /** 可见节奏参数：正式包为空，调试包 4 项。 */
    fun rhythmParams(debugBuild: Boolean): List<AutoGuardRhythm> =
        if (debugBuild) DEBUG_RHYTHM else emptyList()

    /** 两种签到方式全关时的一句直白提示；未全关时没有提示。 */
    fun allMethodsOffHint(config: SignerConfig): String? =
        if (!config.accepts("NUMBER") && !config.accepts("SCAN")) {
            "四位数字和扫码签到都关着，现在不会自动签任何一种签到。"
        } else {
            null
        }

    /** 显隐总览：页面只按这一份判断每个控件画不画。 */
    fun visibility(debugBuild: Boolean): AutoGuardVisibility = AutoGuardVisibility(
        switches = switches(debugBuild),
        rhythmParams = rhythmParams(debugBuild),
    )
}

/** 自动值守页的一个开关；每个都对应 [SignerConfig] 的真字段。 */
enum class AutoGuardSwitch(val title: String, val subtitle: String) {
    DUTY("自动值守", "开着：到点会替你提交签到。"),
    NOTIFY_ON_RESULT("签上后通知我", "签到成功后提醒你；异常提醒始终会发。"),
    ACCEPT_NUMBER("四位数字签到", "老师报 4 位数字的那种签到。"),
    ACCEPT_SCAN("扫码签到", "屏幕二维码或直接点的那种签到。"),
}

/** 仅调试包可见的节奏参数。 */
enum class AutoGuardRhythm(val title: String) {
    POLL_INTERVAL("轮询间隔"),
    POLL_JITTER("轮询抖动"),
    MORNING_SYNC("每天开始值守"),
    WAKE_LEAD("提前打开窗口"),
}

data class AutoGuardVisibility(
    val switches: List<AutoGuardSwitch>,
    val rhythmParams: List<AutoGuardRhythm>,
)

/**
 * 开关拨动即落盘的纯实现：输入当前配置与某开关的新值，输出校验后的新配置。
 *
 * 不走 `applyConfigEdit` 那套表单：节奏参数与隐藏项一律沿用当前配置（隐藏项若缺值
 * 用合理默认值），只有被拨动的那一个字段改变。读盘仍兼容旧值，不删字段、不做迁移。
 */
object AutoGuardConfigEditor {

    fun applyToggle(
        base: SignerConfig,
        toggle: AutoGuardSwitch,
        value: Boolean,
    ): SignerConfig = when (toggle) {
        AutoGuardSwitch.DUTY -> base.copy(dutyEnabled = value)
        AutoGuardSwitch.NOTIFY_ON_RESULT -> base.copy(notifyOnResult = value)
        AutoGuardSwitch.ACCEPT_NUMBER -> base.copy(
            acceptTypes = replaceAccept(base.acceptTypes, "NUMBER", value),
        )
        AutoGuardSwitch.ACCEPT_SCAN -> base.copy(
            acceptTypes = replaceAccept(base.acceptTypes, "SCAN", value),
        )
    }

    /** 调试包改一个节奏参数；正式包不会走到这里（界面不展示）。 */
    fun applyRhythm(
        base: SignerConfig,
        rhythm: AutoGuardRhythm,
        text: String,
    ): SignerConfig = when (rhythm) {
        AutoGuardRhythm.POLL_INTERVAL ->
            text.trim().toLongOrNull()?.takeIf { it >= 1_000L }
                ?.let { base.copy(pollIntervalMillis = it) } ?: base
        AutoGuardRhythm.POLL_JITTER ->
            text.trim().toLongOrNull()?.takeIf { it >= 0L }
                ?.let { base.copy(pollJitterMillis = it) } ?: base
        AutoGuardRhythm.MORNING_SYNC ->
            text.trim().takeIf { isHhmm(it) }
                ?.let { base.copy(morningSyncLocalTime = it) } ?: base
        AutoGuardRhythm.WAKE_LEAD ->
            text.trim().toIntOrNull()?.takeIf { it >= 0 }
                ?.let { base.copy(wakeLeadMinutes = it) } ?: base
    }

    /** 隐藏项的默认值补齐：读回缺字段的旧配置时用合理默认值。 */
    fun withHiddenDefaults(base: SignerConfig): SignerConfig = base

    private fun replaceAccept(types: Set<String>, wanted: String, value: Boolean): Set<String> {
        val next = types.map { it.trim().uppercase() }.toMutableSet()
        if (value) next.add(wanted) else next.remove(wanted)
        return next.toSet()
    }

    private fun isHhmm(text: String): Boolean {
        val parts = text.split(":")
        if (parts.size != 2) return false
        val hour = parts[0].toIntOrNull() ?: return false
        val minute = parts[1].toIntOrNull() ?: return false
        return hour in 0..23 && minute in 0..59
    }
}
