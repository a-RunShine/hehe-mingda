package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「我的」页值投影（#245）。
 *
 * 只断言投影出口：九行的顺序、每行写什么字、用什么语气。
 * 这些判断原来散在 `guardSub` / `accountSub` / `permSubtitle` 里，只能靠读代码确认。
 */
class MeRowProjectorTest {

    private fun normal() = MeFacts(
        syncing = false,
        dutyEnabled = true,
        permGranted = 3,
        rooms = MeRoomsFact.Scanned(matched = 6, unmatched = 0),
        lastSyncText = "上次同步 12-04 13:07",
        maxWeek = 20,
        widgetCount = 0,
    )

    private fun project(facts: MeFacts) = MeRowProjector.project(facts)

    private fun MeProjection.row(id: MeRowId): MeRow = rows.single { it.id == id }

    @Test
    fun `正常登录且值守开着时各行按固定顺序给出状态`() {
        val projection = project(normal())

        assertEquals(
            listOf(
                "自动值守", "权限检查", "测试模拟", "教学楼位置", "教务账号",
                "课表配置", "学期洞察", "记录日志", "桌面小组件", "外观", "关于",
            ),
            projection.rows.map { it.title },
        )
        assertEquals(MeRowId.DUTY, projection.rows[0].id)
        assertEquals(MeRowId.WIDGETS, projection.rows[8].id)
        assertEquals(MeRowId.APPEARANCE, projection.rows[9].id)
        assertEquals(MeRowId.ABOUT, projection.rows[10].id)

        assertEquals(MeConnection("已连接", MeValueTone.OK), projection.connection)
        assertEquals(MeRowValue("进行中", MeValueTone.OK), projection.row(MeRowId.DUTY).value)
        assertEquals(MeRowValue("3/3", MeValueTone.NORMAL), projection.row(MeRowId.PERMS).value)
        assertEquals(MeRowValue("6 栋", MeValueTone.NORMAL), projection.row(MeRowId.ROOMS).value)
        assertEquals(MeRowValue("12-04 13:07", MeValueTone.NORMAL), projection.row(MeRowId.ACCOUNT).value)
        assertEquals(MeRowValue("20 周", MeValueTone.NORMAL), projection.row(MeRowId.TIMETABLE).value)
        assertEquals(MeRowValue("未添加", MeValueTone.NORMAL), projection.row(MeRowId.WIDGETS).value)
    }

    @Test
    fun `外观行显示当前选择的中文名`() {
        assertEquals(
            MeRowValue("跟随系统", MeValueTone.NORMAL),
            project(normal()).row(MeRowId.APPEARANCE).value,
        )
        assertEquals(
            MeRowValue("浅色", MeValueTone.NORMAL),
            project(normal().copy(appearance = Appearance.LIGHT)).row(MeRowId.APPEARANCE).value,
        )
        assertEquals(
            MeRowValue("深色", MeValueTone.NORMAL),
            project(normal().copy(appearance = Appearance.DARK)).row(MeRowId.APPEARANCE).value,
        )
    }

    @Test
    fun `没有状态的三行只留标题`() {
        val projection = project(normal())
        for (id in listOf(MeRowId.SIM, MeRowId.LOG, MeRowId.ABOUT)) {
            assertEquals(MeRowValue.EMPTY, projection.row(id).value)
        }
    }

    @Test
    fun `值守关着时行值与连接胶囊一起变成已关闭`() {
        val projection = project(normal().copy(dutyEnabled = false))
        assertEquals(MeRowValue("已关闭", MeValueTone.WARN), projection.row(MeRowId.DUTY).value)
        assertEquals(MeConnection("已关闭", MeValueTone.NORMAL), projection.connection)
    }

    @Test
    fun `同步中时胶囊变蓝_账号行写正在同步`() {
        val projection = project(normal().copy(syncing = true))
        assertEquals(MeConnection("同步中", MeValueTone.LIVE), projection.connection)
        assertEquals(MeRowValue("正在同步…", MeValueTone.NORMAL), projection.row(MeRowId.ACCOUNT).value)
        // 值守本身没变，同步中不该把这一行也染黄。
        assertEquals(MeRowValue("进行中", MeValueTone.OK), projection.row(MeRowId.DUTY).value)
    }

    @Test
    fun `权限不满三项时该行标琥珀`() {
        assertEquals(
            MeRowValue("2/3", MeValueTone.WARN),
            project(normal().copy(permGranted = 2)).row(MeRowId.PERMS).value,
        )
        assertEquals(
            MeRowValue("0/3", MeValueTone.WARN),
            project(normal().copy(permGranted = 0)).row(MeRowId.PERMS).value,
        )
    }

    @Test
    fun `有未匹配地点时位置行标琥珀并优先报未匹配数`() {
        val unmatched = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 1, unmatched = 2)))
        assertEquals(MeRowValue("2 处未匹配", MeValueTone.WARN), unmatched.row(MeRowId.ROOMS).value)

        val matchedOnly = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 3, unmatched = 0)))
        assertEquals(MeRowValue("3 栋", MeValueTone.NORMAL), matchedOnly.row(MeRowId.ROOMS).value)

        val emptyScan = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 0, unmatched = 0)))
        assertEquals(MeRowValue("暂无", MeValueTone.NORMAL), emptyScan.row(MeRowId.ROOMS).value)

        val unknown = project(normal().copy(rooms = MeRoomsFact.Unknown))
        assertEquals(MeRowValue.EMPTY, unknown.row(MeRowId.ROOMS).value)
    }

    @Test
    fun `弹层标题下的计数只在已添加时出现`() {
        assertEquals(null, MeRowProjector.widgetCountLine(0))
        assertEquals("已添加 1 个", MeRowProjector.widgetCountLine(1))
        assertEquals("已添加 12 个", MeRowProjector.widgetCountLine(12))
    }

    @Test
    fun `组件数量决定入口行文案`() {
        assertEquals(
            MeRowValue("未添加", MeValueTone.NORMAL),
            project(normal().copy(widgetCount = 0)).row(MeRowId.WIDGETS).value,
        )
        assertEquals(
            MeRowValue("已添加 1 个", MeValueTone.OK),
            project(normal().copy(widgetCount = 1)).row(MeRowId.WIDGETS).value,
        )
        assertEquals(
            MeRowValue("已添加 3 个", MeValueTone.OK),
            project(normal().copy(widgetCount = 3)).row(MeRowId.WIDGETS).value,
        )
    }

    @Test
    fun `同步文案只去掉前缀_异常文案原样保留`() {
        assertEquals(
            MeRowValue("今天 12:00", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "上次同步 今天 12:00")).row(MeRowId.ACCOUNT).value,
        )
        assertEquals(
            MeRowValue("尚未同步", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "尚未同步")).row(MeRowId.ACCOUNT).value,
        )
        assertEquals(
            MeRowValue("课表缓存损坏，请重新同步", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "课表缓存损坏，请重新同步")).row(MeRowId.ACCOUNT).value,
        )
    }

    @Test
    fun `学期周数未知时不硬塞零周`() {
        assertEquals(
            MeRowValue.EMPTY,
            project(normal().copy(maxWeek = 0)).row(MeRowId.TIMETABLE).value,
        )
    }

}
