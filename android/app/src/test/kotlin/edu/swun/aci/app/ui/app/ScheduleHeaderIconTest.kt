package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课表顶栏矢量折角图标：路径常量与 24×24 画布约束。
 *
 * 顶栏的周次下拉、学期下拉与前后翻周箭头改用同一套圆头描边矢量折角；
 * 这里钉住路径数据，避免以后又退回字形或改坏画布坐标。
 */
class ScheduleHeaderIconTest {

    @Test
    fun `三个折角路径匹配 24 画布约定`() {
        assertEquals("M6 9l6 6 6-6", LineIcons.CHEVRON_DOWN)
        assertEquals("M15 18l-6-6 6-6", LineIcons.CHEVRON_LEFT)
        assertEquals("M9 18l6-6-6-6", LineIcons.CHEVRON_RIGHT)
    }

    @Test
    fun `折角端点都落在 24 画布内且左右镜像`() {
        val down = parseChevron(LineIcons.CHEVRON_DOWN)
        assertEquals(listOf(6f to 9f, 12f to 15f, 18f to 9f), down)
        val left = parseChevron(LineIcons.CHEVRON_LEFT)
        assertEquals(listOf(15f to 18f, 9f to 12f, 15f to 6f), left)
        val right = parseChevron(LineIcons.CHEVRON_RIGHT)
        assertEquals(listOf(9f to 18f, 15f to 12f, 9f to 6f), right)
        for (stroke in listOf(down, left, right)) {
            for ((x, y) in stroke) {
                assertTrue("x=$x 超出 0..24", x in 0f..24f)
                assertTrue("y=$y 超出 0..24", y in 0f..24f)
            }
        }
        // 左右折角互为镜像；朝下的折角左右对称。
        assertEquals(left.map { (x, y) -> (24f - x) to y }, right)
        assertEquals(down, down.reversed().map { (x, y) -> (24f - x) to y })
    }

    /** 只解析本测试用到的 `M/L/l` 绝对与相对直线命令（命令字母可紧贴数字）。 */
    private fun parseChevron(data: String): List<Pair<Float, Float>> {
        val tokens = Regex("[MLl]|-?[0-9]+(?:\\.[0-9]+)?").findAll(data).map { it.value }.toList()
        val points = mutableListOf<Pair<Float, Float>>()
        var index = 0
        var cursorX = 0f
        var cursorY = 0f
        while (index < tokens.size) {
            val token = tokens[index]
            when (token) {
                "M", "L" -> {
                    val x = tokens[index + 1].toFloat()
                    val y = tokens[index + 2].toFloat()
                    points.add(x to y)
                    cursorX = x
                    cursorY = y
                    index += 3
                }
                "l" -> {
                    // 相对直线命令：后续数字对按快捷键规则逐个消费。
                    index += 1
                    while (index + 1 < tokens.size && tokens[index] !in setOf("M", "L", "l")) {
                        cursorX += tokens[index].toFloat()
                        cursorY += tokens[index + 1].toFloat()
                        points.add(cursorX to cursorY)
                        index += 2
                    }
                }
                else -> error("不支持的命令：$token")
            }
        }
        return points
    }
}
