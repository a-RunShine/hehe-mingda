package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 课程类型来源解析的契约。
 *
 * 真实抓包确认服务端不提供课程性质（见 docs/investigation/course-nature-2026-12-07.md），
 * 所以来源只有两种：用户手动覆盖（手动）与课名关键词推断（推测）。
 * 优先级固定为 **手动 > 推断**。
 */
class CourseKindResolverTest {

    @Test
    @DisplayName("手动覆盖优先于课名推断：实验选修手动标公共课 -> PUB / 手动")
    fun manualOverridesInferred() {
        val r = CourseKindResolver.resolve(
            "实验选修",
            InsightEngine.CourseLabelOverride(type = InsightEngine.kindKey(InsightEngine.CourseKind.PUB)),
        )
        assertEquals(InsightEngine.CourseKind.PUB, r.kind, "手动改过的类型不能被课名推断盖掉")
        assertEquals(CourseKindSource.MANUAL, r.source)
    }

    @Test
    @DisplayName("没有手动覆盖时按课名推断，来源是推测")
    fun infersWhenNoManualKind() {
        val r = CourseKindResolver.resolve("计算机组成原理", null)
        assertEquals(InsightEngine.CourseKind.MAJOR, r.kind)
        assertEquals(CourseKindSource.INFERRED, r.source)
    }

    @Test
    @DisplayName("推断优先级与原型同序：实验先于选修，美育整词先于美育鉴赏")
    fun inferredPriorityMatchesPrototype() {
        assertEquals(InsightEngine.CourseKind.EXP, CourseKindResolver.resolve("实验选修", null).kind)
        assertEquals(InsightEngine.CourseKind.EXP, CourseKindResolver.resolve("程序设计上机", null).kind)
        assertEquals(InsightEngine.CourseKind.PUB, CourseKindResolver.resolve("美育", null).kind)
        assertEquals(InsightEngine.CourseKind.PUB, CourseKindResolver.resolve("美育鉴赏", null).kind)
        assertEquals(InsightEngine.CourseKind.ELE, CourseKindResolver.resolve("通识选修", null).kind)
        assertEquals(InsightEngine.CourseKind.ELE, CourseKindResolver.resolve("艺术鉴赏", null).kind)
        assertEquals(InsightEngine.CourseKind.PUB, CourseKindResolver.resolve("大学英语", null).kind)
        assertEquals(InsightEngine.CourseKind.MAJOR, CourseKindResolver.resolve("线性代数", null).kind)
    }

    @Test
    @DisplayName("两种来源都有用户可见标签：手动 / 推测")
    fun sourceLabels() {
        assertEquals("手动", CourseKindSource.MANUAL.label)
        assertEquals("推测", CourseKindSource.INFERRED.label)
    }
}
