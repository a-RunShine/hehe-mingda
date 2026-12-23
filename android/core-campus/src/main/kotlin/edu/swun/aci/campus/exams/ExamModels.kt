package edu.swun.aci.campus.exams

import java.time.LocalDateTime

/**
 * 一门期末考试的只读记录（正方 JWXT 考试安排查询）。
 *
 * 时间字段保留原始字符串 [timeText]，并尽量解析出 [startAt] 与 [endAt]；
 * 接口格式异常时两个 `LocalDateTime` 留 `null`，不编造时间、不崩溃。
 */
data class ExamItem(
    val courseName: String,
    val termId: String,
    val timeText: String,
    val startAt: LocalDateTime? = null,
    val endAt: LocalDateTime? = null,
    val location: String = "",
    val campus: String = "",
    val seatNumber: String = "",
    val examMode: String = "",
    val examName: String = "",
    val courseCode: String = "",
    val isRetake: Boolean = false,
    val remark: String = "",
)

/**
 * 正方期末考试查询的来源返回语义。
 *
 * 四态分开，不把失败压成空数据：
 * - [Ok]：接口正常返回，可能为空表（本学期暂无考试安排）；
 * - [NoData]：响应缺少可用 `items` 字段；
 * - [SessionExpired]：会话失效或需要重新验证；
 * - [TransportFailed]：网络、协议或 JSON 解析失败。
 */
sealed class ExamFetch {
    data class Ok(val items: List<ExamItem>) : ExamFetch()

    data object NoData : ExamFetch()

    data class SessionExpired(val detail: String) : ExamFetch()

    data class TransportFailed(val detail: String) : ExamFetch()
}
