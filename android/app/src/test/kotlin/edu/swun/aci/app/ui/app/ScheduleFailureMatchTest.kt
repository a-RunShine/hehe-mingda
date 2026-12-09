package edu.swun.aci.app.ui.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课表「没签上」只标真正失败的那一段（#223）。
 *
 * 同名课程一天有两段时，只按课程名会给两段都挂徽标，用户可能点到没有失败的那一段。
 */
class ScheduleFailureMatchTest {

    @Test
    fun `同名两段只标时间一致的那一段`() {
        assertTrue(
            blockMatchesFailure(
                courseName = "高等数学",
                courseTime = "08:30-10:05",
                blockCourseName = "高等数学",
                blockStart = "08:30",
                blockEnd = "10:05",
            ),
        )
        assertFalse(
            "同名课程的 3-4 节没有失败，不能跟着挂徽标",
            blockMatchesFailure(
                courseName = "高等数学",
                courseTime = "08:30-10:05",
                blockCourseName = "高等数学",
                blockStart = "10:20",
                blockEnd = "11:55",
            ),
        )
    }

    @Test
    fun `课程名不同不匹配`() {
        assertFalse(
            blockMatchesFailure(
                courseName = "大学物理",
                courseTime = "08:30-10:05",
                blockCourseName = "高等数学",
                blockStart = "08:30",
                blockEnd = "10:05",
            ),
        )
    }

    @Test
    fun `任一侧缺时间时退回按课程名匹配`() {
        assertTrue(
            blockMatchesFailure(
                courseName = "高等数学",
                courseTime = "",
                blockCourseName = "高等数学",
                blockStart = "08:30",
                blockEnd = "10:05",
            ),
        )
        assertTrue(
            blockMatchesFailure(
                courseName = "高等数学",
                courseTime = "08:30-10:05",
                blockCourseName = "高等数学",
                blockStart = "",
                blockEnd = "",
            ),
        )
    }
}
