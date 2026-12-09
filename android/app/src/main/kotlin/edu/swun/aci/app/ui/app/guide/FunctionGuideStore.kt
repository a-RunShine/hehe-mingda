package edu.swun.aci.app.ui.app.guide

/**
 * 功能引导存储的最小键值接口。
 *
 * 正式实现是独立 SharedPreferences 文件（见 [SharedPreferencesGuideKeyValue]）；
 * JVM 单测注入内存实现即可，不需要 Android 运行时。键名与字符串格式只属于
 * [FunctionGuideStore]，调用方看不到。
 */
interface GuideKeyValue {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

/**
 * 功能引导的持久化：是否播放过、是否有待播放标记、哪些步骤已完成。
 *
 * **不复用 `onboarded`**：那个标记只表示登录前的「使用须知」已同意。两者混用会让
 * 老用户升级后要么被重新弹引导，要么永远看不到引导。
 *
 * 对外只暴露三个事实与对应的 mark 方法；键名、分隔符、解析容错全部留在内部。
 * 解析遵循「坏的只是这一项」：未知标识丢弃、重复项合并、空串与损坏串都读成空集合，
 * 不让一条脏记录把整个引导卡死。
 */
class FunctionGuideStore(private val values: GuideKeyValue) {

    /** 是否播放过一次（显示即算播放过）。 */
    val seen: Boolean
        get() = values.getBoolean(KEY_SEEN, false)

    /** 登录提交成功时写入的待播放标记；老用户升级后没有它。 */
    val pending: Boolean
        get() = values.getBoolean(KEY_PENDING, false)

    /** 已完成的步骤；顺序按 [GuideStep] 声明顺序，与写入顺序无关。 */
    val completedSteps: Set<GuideStep>
        get() = decode(values.getString(KEY_COMPLETED_STEPS))

    fun markSeen() {
        values.putBoolean(KEY_SEEN, true)
    }

    fun markPending() {
        values.putBoolean(KEY_PENDING, true)
    }

    fun clearPending() {
        values.putBoolean(KEY_PENDING, false)
    }

    /** 标记一步完成；重复标记同一项是幂等的。 */
    fun markCompleted(step: GuideStep) {
        val next = completedSteps + step
        values.putString(KEY_COMPLETED_STEPS, encode(next))
    }

    private fun encode(steps: Set<GuideStep>): String =
        GuideStep.entries.filter { it in steps }.joinToString(SEPARATOR) { it.id }

    private fun decode(raw: String?): Set<GuideStep> =
        raw.orEmpty()
            .split(SEPARATOR)
            .mapNotNull { token -> GuideStep.entries.firstOrNull { it.id == token.trim() } }
            .toSet()

    private companion object {
        const val KEY_SEEN = "function_guide_seen"
        const val KEY_PENDING = "function_guide_pending"
        const val KEY_COMPLETED_STEPS = "function_guide_completed_steps"
        const val SEPARATOR = ","
    }
}

/**
 * 内存键值：预览、截图夹具与 AppRoot 没拿到正式存储时的兜底。
 *
 * 不落盘意味着进程重启后从头开始；正式 App 始终由 MainActivity 注入
 * SharedPreferences 实现。
 */
class InMemoryGuideKeyValue : GuideKeyValue {

    private val values = mutableMapOf<String, Any>()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        values[key] as? Boolean ?: defaultValue

    override fun putBoolean(key: String, value: Boolean) {
        values[key] = value
    }

    override fun getString(key: String): String? = values[key] as? String

    override fun putString(key: String, value: String) {
        values[key] = value
    }
}
