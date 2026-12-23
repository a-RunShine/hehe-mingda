package edu.swun.aci.app

import edu.swun.aci.app.data.ScheduleTermCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTermCatalogTest {

    @Test
    fun `课表学期切换按入学年份过滤入学前学期`() {
        val choices = ScheduleTermCatalog.choices(
            gatewayTermIds = listOf("2023-2024-1", "2024-2025-1", "2025-2026-1"),
            activeTermId = "2025-2026-1",
            cachedTermIds = listOf("2023-2024-2"),
            admissionYear = 2024,
        )
        assertEquals(
            listOf("2025-2026-1", "2024-2025-1"),
            choices.map { it.id },
        )
    }

    @Test
    fun `没有入学年份时用学号前四位过滤`() {
        val choices = ScheduleTermCatalog.choices(
            gatewayTermIds = listOf("2022-2023-1", "2024-2025-1"),
            activeTermId = "2024-2025-1",
            admissionYear = null,
            fallbackUsername = "202400000001",
        )
        assertEquals(listOf("2024-2025-1"), choices.map { it.id })
    }

    @Test
    fun `过滤后会为空时回退原列表不误藏学期`() {
        val choices = ScheduleTermCatalog.choices(
            gatewayTermIds = listOf("2020-2021-1"),
            activeTermId = "2020-2021-1",
            admissionYear = 2024,
        )
        assertTrue(choices.any { it.id == "2020-2021-1" })
    }
}
