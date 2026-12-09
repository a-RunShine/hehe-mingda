package edu.swun.aci.signer

/**
 * 时间文本格式化（`HH:mm:ss`）—— 纯函数，不读墙钟、不依赖时区数据库。
 *
 * 为什么单独成一处：真机反馈里「后台探活通知不再更新」的直接判据是**通知文本里有没有
 * 换时间**。所以三处（通知进度、屏内运行日志、预约确认通知）必须用同一个格式化口径；
 * 各写一份 `SimpleDateFormat` 的后果是有的带秒、有的不带，用户看不出「到底刷新没有」。
 *
 * 为什么不用 `SimpleDateFormat`：它是**有状态且非线程安全**的，被多个线程共用时
 * 会静默输出错乱的时间。这里的算术是纯整数，任何线程、任何机器结果一致。
 *
 * @param epochMillis    Unix 毫秒时间戳
 * @param offsetMillis   相对 UTC 的偏移（东八区 = +8h）。由调用方从系统时区取，
 *                       纯模块因此不必碰 `TimeZone.getDefault()` —— 那会让单测与机器时区耦合。
 */
object ClockText {

    private const val MILLIS_PER_SECOND = 1_000L
    private const val MILLIS_PER_MINUTE = 60_000L
    private const val MILLIS_PER_HOUR = 3_600_000L
    private const val MILLIS_PER_DAY = 86_400_000L

    /** 格式化成 `HH:mm:ss`（24 小时制，永远是两位数）。 */
    fun format(epochMillis: Long, offsetMillis: Int = 0): String {
        val shifted = epochMillis + offsetMillis
        // 向负无穷取整：1970 年之前的负时间戳不会出现，但这里把语义写死更省心。
        val inDay = Math.floorMod(shifted, MILLIS_PER_DAY)
        val hours = (inDay / MILLIS_PER_HOUR).toInt()
        val minutes = ((inDay % MILLIS_PER_HOUR) / MILLIS_PER_MINUTE).toInt()
        val seconds = ((inDay % MILLIS_PER_MINUTE) / MILLIS_PER_SECOND).toInt()
        return pad(hours) + ":" + pad(minutes) + ":" + pad(seconds)
    }

    /** `LocalDateTime` -> `HH:mm:ss`（状态栏/通知进度统一带秒）。 */
    fun hhmmss(value: java.time.LocalDateTime): String =
        pad(value.hour) + ":" + pad(value.minute) + ":" + pad(value.second)

    /** `LocalDateTime` -> `HH:mm`（时段文案用）。 */
    fun hhmm(value: java.time.LocalDateTime): String =
        pad(value.hour) + ":" + pad(value.minute)

    /** 距离触发时刻还有多久的人类可读形态（预约确认通知用它）。 */
    fun describeDelay(triggerAtMillis: Long, nowMillis: Long): String {
        val delta = triggerAtMillis - nowMillis
        if (delta <= 0L) return "已到点"
        val totalSeconds = (delta + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return if (minutes <= 0L) {
            seconds.toString() + " 秒后"
        } else if (seconds == 0L) {
            minutes.toString() + " 分钟后"
        } else {
            minutes.toString() + " 分 " + seconds + " 秒后"
        }
    }

    private fun pad(value: Int): String = if (value < 10) "0" + value else value.toString()
}
