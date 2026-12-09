package edu.swun.aci.signer

/**
 * 课程性质的来源。教务三条课表接口都不返回课程性质字段
 * （2026-12-07 抓包，见 docs/investigation/course-nature-2026-12-07.md），
 * 所以只有两种真实来源：用户手动覆盖，或按课名关键词推断。
 *
 * 不设 SERVER / UNKNOWN：没有生产来源的枚举值只会成为一条永远走不到的分支。
 */
enum class CourseKindSource(val label: String) {
    /** 用户在「课程标签与学分」里手动改过。 */
    MANUAL("手动"),

    /** 按课名关键词推断，界面必须标成「推测」，不能当成事实。 */
    INFERRED("推测"),
}

/** 一门课的显示类型与它的来源。 */
data class ResolvedCourseKind(
    val kind: InsightEngine.CourseKind,
    val source: CourseKindSource,
)

/**
 * 课程类型的唯一解析入口：**手动覆盖 > 课名关键词推断**。
 *
 * 关键词正则是从 `InsightEngine.inferType` 原样搬来的（原型 insight.html L560–566 同序），
 * 顺序就是优先级：实验必须先于选修，公共关键词整条排在选修前。
 * 调用方只交原始覆盖对象，`type` 字符串 → 枚举的转换收在这里，
 * 避免每个调用点自己知道 `kindOf` 与覆盖表的结构。
 */
object CourseKindResolver {

    fun resolve(
        courseName: String,
        override: InsightEngine.CourseLabelOverride?,
    ): ResolvedCourseKind {
        val manualKind = override?.type?.let(InsightEngine::kindOf)
        return if (manualKind != null) {
            ResolvedCourseKind(manualKind, CourseKindSource.MANUAL)
        } else {
            ResolvedCourseKind(inferKind(courseName), CourseKindSource.INFERRED)
        }
    }

    /** 原型 inferType（L560–566）的同序正则；实验 > 公共 > 选修 > 思政英语 > 专业课。 */
    private fun inferKind(name: String): InsightEngine.CourseKind = when {
        name.contains(Regex("实验|实训|上机")) -> InsightEngine.CourseKind.EXP
        name.contains(
            Regex("体育|军事|形势与政策|劳动|安全教育|心理健康|职业生涯|就业指导|美育|军事理论"),
        ) -> InsightEngine.CourseKind.PUB
        name.contains(Regex("选修|通识|美育鉴赏|艺术鉴赏")) -> InsightEngine.CourseKind.ELE
        name.contains(Regex("思想政治|马克思主义|毛泽东|思想道德|近现代史|大学英语|英语")) -> InsightEngine.CourseKind.PUB
        else -> InsightEngine.CourseKind.MAJOR
    }
}
