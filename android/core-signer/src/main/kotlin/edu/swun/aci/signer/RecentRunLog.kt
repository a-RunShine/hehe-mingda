package edu.swun.aci.signer

/**
 * 「最近运行日志」——真机上不接电脑也能看到的**脱敏**回放。
 *
 * 为什么需要它：锁屏测试跑完、解锁回到 App，如果只有一条系统通知摘要，用户无法回答
 * 「刚才每轮到底花了多久、卡在哪一轮、是 400 还是 412」。而拿不到 `adb logcat` 是常态
 * （现场没有电脑）。所以把最近若干条记录留在应用内，解锁后一眼可见。
 *
 * 三条硬约束：
 *  1. **脱敏在写入这一处发生**（[RedactedSummary.scrub]），不指望调用方记得；
 *  2. **只保留最近 [MAX_ENTRIES] 条**，且单条限长 —— 这是 UI，不是审计归档；
 *  3. **不含密码 / 学号 / 姓名 / Cookie 值**：入口只剩脱敏后的自由文本。
 *
 * 纯函数在这一层，落盘（SharedPreferences）在 :app 的 `RecentRunLogStore`。
 * 分开的理由：编码/截断/排序这类判断能被 JVM 单测钉死，而 SharedPreferences 只能在
 * 真机或 Robolectric 上跑。
 */
object RecentRunLog {

    /** 只保留最近 30 条：再多就滚不动了，而且旧记录对排查没有价值。 */
    const val MAX_ENTRIES: Int = 30

    /** 单条正文上限。锁屏通知与摘要都是这个量级，超出的部分没有人读。 */
    const val MAX_TEXT_LENGTH: Int = 240

    /** 条目之间的分隔符：正文里的换行在 [normalizeText] 里已被压平，所以安全。 */
    private const val SEPARATOR = '\u0001'

    /** 日期与时钟之间的分隔符：只出现在编码的「时间部分」内部，不与 [SEPARATOR] 混用。 */
    private const val DATE_SEPARATOR = '|'

    /**
     * 规范化一条正文：脱敏 -> 压平换行 -> 去首尾空白 -> 限长。
     *
     * 为什么要压平换行：存储是「一行一条」，正文里带换行会把一条记录拆成两条，
     * 于是「最近 30 条」变成 30 个碎片。压成空格是可接受的损失。
     */
    fun normalizeText(text: String?): String {
        val scrubbed = RedactedSummary.scrub(text.orEmpty())
        val flat = scrubbed.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
        val collapsed = flat.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        return if (collapsed.length > MAX_TEXT_LENGTH) {
            collapsed.take(MAX_TEXT_LENGTH - 1) + "…"
        } else {
            collapsed
        }
    }

    /**
     * 追加一条并裁剪到 [MAX_ENTRIES]。
     *
     * 新条目在**末尾**（时间正序），裁剪从头部丢 —— 这样「刷新」按钮拿到的列表
     * 天然是「最新的在下面」，用户滚动方向与聊天一致。
     */
    fun append(existing: List<RunLogEntry>, entry: RunLogEntry): List<RunLogEntry> {
        val next = ArrayList<RunLogEntry>(existing.size + 1)
        next.addAll(existing)
        next.add(entry.copy(text = normalizeText(entry.text)))
        return if (next.size > MAX_ENTRIES) next.subList(next.size - MAX_ENTRIES, next.size).toList() else next
    }

    /** 一条记录的人类可读形态：`12:03:11 · 第 2 轮 ok · 耗时 812ms`。 */
    fun render(entry: RunLogEntry): String {
        val clock = entry.clock.trim()
        val text = normalizeText(entry.text)
        return if (clock.isEmpty()) text else clock + " · " + text
    }

    /**
     * 编码成单行字符串（SharedPreferences 只能存字符串）。
     *
     * 有日期时写成三段 `日期|时钟` + [SEPARATOR] + 正文；没有日期仍保持旧的两段式，
     * 这样升级后**旧的存储照样读得回来**，新条目也不会丢日期（#150 A2）。
     */
    fun encode(entries: List<RunLogEntry>): String =
        entries.joinToString("\n") { entry ->
            val clockPart = entry.date?.let { it + DATE_SEPARATOR + entry.clock } ?: entry.clock
            clockPart + SEPARATOR + entry.text
        }

    /**
     * 从字符串解码。**任何畸形行都跳过而不是抛异常**：这是一块「给人看的日志」，
     * 它坏了不该让整个界面打不开；但也不能静默当成「没有日志」而不留下痕迹 ——
     * 调用方拿到的是空列表，界面会显示「暂无记录」，与「从没跑过」一致，可接受。
     */
    fun decode(raw: String?): List<RunLogEntry> {
        if (raw.isNullOrEmpty()) return emptyList()
        val out = ArrayList<RunLogEntry>()
        for (line in raw.split('\n')) {
            if (line.isEmpty()) continue
            val index = line.indexOf(SEPARATOR)
            if (index <= 0) continue
            val clockPart = line.substring(0, index)
            val text = line.substring(index + 1)
            if (text.isBlank()) continue
            // 新三段式带日期；旧两段式没有分隔符，date = null（兼容读回）。
            val dateSplit = clockPart.indexOf(DATE_SEPARATOR)
            val date = if (dateSplit > 0) clockPart.substring(0, dateSplit) else null
            val clock = if (dateSplit > 0) clockPart.substring(dateSplit + 1) else clockPart
            if (clock.isBlank()) continue
            out.add(RunLogEntry(clock = clock, text = text, date = date))
        }
        return if (out.size > MAX_ENTRIES) out.subList(out.size - MAX_ENTRIES, out.size).toList() else out
    }
}

/**
 * 一条运行记录。
 *
 * @param clock 已格式化好的本地时间（`HH:mm:ss`）。格式化放在 :app 侧，
 *              因为纯 JVM 模块里碰时区会让单测与机器时区耦合。
 * @param text  正文，写入前一定过 [RecentRunLog.normalizeText]。
 * @param date  条目所属日期（`YYYY-MM-DD`，由 :app 侧写入）。null = 升级前的存量记录，
 *              日期未知 —— 「记录日志」页只在看今天时才展示它（#150 A2）。
 */
data class RunLogEntry(
    val clock: String,
    val text: String,
    val date: String? = null,
)
