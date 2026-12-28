package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「我的」页入口投影（#245 / #41）。
 *
 * 只断言投影出口：一级 9 项、折叠区 2 项、调试包 2 项的顺序、可见性与每行文案，
 * 页面 Composables 不承载可见性判断。
 */
class MeRowProjectorTest {

    private fun normal(debugBuild: Boolean = false) = MeFacts(
        syncing = false,
        dutyEnabled = true,
        permGranted = 3,
        rooms = MeRoomsFact.Scanned(matched = 6, unmatched = 0),
        lastSyncText = "上次同步 12-04 13:07",
        maxWeek = 20,
        widgetCount = 0,
        debugBuild = debugBuild,
    )

    private fun project(facts: MeFacts) = MeRowProjector.project(facts)

    private fun List<MeRow>.row(id: MeRowId): MeRow = single { it.id == id }

    @Test
    fun `正式包一级页固定九项且顺序固定_桌面小组件留在常用区`() {
        val projection = project(normal(debugBuild = false))
        assertEquals(
            listOf("教务账号", "自动值守", "图书馆座位", "权限检查", "课表配置", "学期洞察", "桌面小组件", "外观", "关于"),
            projection.primary.map { it.title },
        )
        assertEquals(
            listOf(
                MeRowId.ACCOUNT, MeRowId.DUTY, MeRowId.SEAT, MeRowId.PERMS, MeRowId.TIMETABLE,
                MeRowId.SEMESTER_INSIGHT, MeRowId.WIDGETS, MeRowId.APPEARANCE, MeRowId.ABOUT,
            ),
            projection.primary.map { it.id },
        )
    }

    @Test
    fun `正式包隐藏测试模拟与快递驿站`() {
        val projection = project(normal(debugBuild = false))
        assertEquals(emptyList<MeRow>(), projection.debug)
        assertEquals(null, projection.primary.firstOrNull { it.id == MeRowId.SIM })
        assertEquals(null, projection.primary.firstOrNull { it.id == MeRowId.PICKUP })
        assertEquals(null, projection.advanced.firstOrNull { it.id == MeRowId.SIM })
    }

    @Test
    fun `调试包额外展示测试模拟与快递驿站两项`() {
        val projection = project(normal(debugBuild = true))
        assertEquals(listOf(MeRowId.SIM, MeRowId.PICKUP), projection.debug.map { it.id })
        assertEquals("测试模拟", projection.debug.row(MeRowId.SIM).title)
        assertEquals("快递驿站（仅调试包）", projection.debug.row(MeRowId.PICKUP).title)
        assertEquals(MeRowValue("仅调试包", MeValueTone.NORMAL), projection.debug.row(MeRowId.PICKUP).value)
        // 正式包的 9 项不受调试包影响。
        assertEquals(9, projection.primary.size)
    }

    @Test
    fun `教学楼位置与记录日志收进折叠区_桌面小组件留在一级页`() {
        val projection = project(normal(debugBuild = false))
        assertEquals(
            listOf("教学楼位置", "记录日志"),
            projection.advanced.map { it.title },
        )
        assertEquals(
            listOf(MeRowId.ROOMS, MeRowId.LOG),
            projection.advanced.map { it.id },
        )
        // 折叠区只剩两项；桌面小组件回到一级列表，不再藏在折叠区里。
        val primaryIds = projection.primary.map { it.id }
        val advancedIds = projection.advanced.map { it.id }
        assertEquals(false, MeRowId.ROOMS in primaryIds)
        assertEquals(false, MeRowId.LOG in primaryIds)
        assertEquals(true, MeRowId.WIDGETS in primaryIds)
        assertEquals(false, MeRowId.WIDGETS in advancedIds)
    }

    @Test
    fun `正常登录且值守开着时各行按固定顺序给出状态`() {
        val projection = project(normal())

        assertEquals(MeConnection("已连接", MeValueTone.OK), projection.connection)
        assertEquals(MeRowValue("进行中", MeValueTone.OK), projection.primary.row(MeRowId.DUTY).value)
        assertEquals(MeRowValue("3/3", MeValueTone.NORMAL), projection.primary.row(MeRowId.PERMS).value)
        assertEquals(MeRowValue("6 栋", MeValueTone.NORMAL), projection.advanced.row(MeRowId.ROOMS).value)
        assertEquals(MeRowValue("12-04 13:07", MeValueTone.NORMAL), projection.primary.row(MeRowId.ACCOUNT).value)
        assertEquals(MeRowValue("20 周", MeValueTone.NORMAL), projection.primary.row(MeRowId.TIMETABLE).value)
        assertEquals(MeRowValue("未添加", MeValueTone.NORMAL), projection.primary.row(MeRowId.WIDGETS).value)
    }

    @Test
    fun `外观行显示当前选择的中文名`() {
        assertEquals(
            MeRowValue("跟随系统", MeValueTone.NORMAL),
            project(normal()).primary.row(MeRowId.APPEARANCE).value,
        )
        assertEquals(
            MeRowValue("浅色", MeValueTone.NORMAL),
            project(normal().copy(appearance = Appearance.LIGHT)).primary.row(MeRowId.APPEARANCE).value,
        )
        assertEquals(
            MeRowValue("深色", MeValueTone.NORMAL),
            project(normal().copy(appearance = Appearance.DARK)).primary.row(MeRowId.APPEARANCE).value,
        )
    }

    @Test
    fun `没有状态的行只留标题`() {
        val projection = project(normal(debugBuild = true))
        assertEquals(MeRowValue.EMPTY, projection.debug.row(MeRowId.SIM).value)
        assertEquals(MeRowValue.EMPTY, projection.advanced.row(MeRowId.LOG).value)
        assertEquals(MeRowValue.EMPTY, projection.primary.row(MeRowId.ABOUT).value)
    }

    @Test
    fun `值守关着时行值与连接胶囊一起变成已关闭`() {
        val projection = project(normal().copy(dutyEnabled = false))
        assertEquals(MeRowValue("已关闭", MeValueTone.WARN), projection.primary.row(MeRowId.DUTY).value)
        assertEquals(MeConnection("已关闭", MeValueTone.NORMAL), projection.connection)
    }

    @Test
    fun `同步中时胶囊变蓝_账号行写正在同步`() {
        val projection = project(normal().copy(syncing = true))
        assertEquals(MeConnection("同步中", MeValueTone.LIVE), projection.connection)
        assertEquals(MeRowValue("正在同步…", MeValueTone.NORMAL), projection.primary.row(MeRowId.ACCOUNT).value)
        // 值守本身没变，同步中不该把这一行也染黄。
        assertEquals(MeRowValue("进行中", MeValueTone.OK), projection.primary.row(MeRowId.DUTY).value)
    }

    @Test
    fun `权限不满三项时该行标琥珀`() {
        assertEquals(
            MeRowValue("2/3", MeValueTone.WARN),
            project(normal().copy(permGranted = 2)).primary.row(MeRowId.PERMS).value,
        )
        assertEquals(
            MeRowValue("0/3", MeValueTone.WARN),
            project(normal().copy(permGranted = 0)).primary.row(MeRowId.PERMS).value,
        )
    }

    @Test
    fun `有未匹配地点时位置行标琥珀并优先报未匹配数`() {
        val unmatched = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 1, unmatched = 2)))
        assertEquals(MeRowValue("2 处未匹配", MeValueTone.WARN), unmatched.advanced.row(MeRowId.ROOMS).value)

        val matchedOnly = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 3, unmatched = 0)))
        assertEquals(MeRowValue("3 栋", MeValueTone.NORMAL), matchedOnly.advanced.row(MeRowId.ROOMS).value)

        val emptyScan = project(normal().copy(rooms = MeRoomsFact.Scanned(matched = 0, unmatched = 0)))
        assertEquals(MeRowValue("暂无", MeValueTone.NORMAL), emptyScan.advanced.row(MeRowId.ROOMS).value)

        val unknown = project(normal().copy(rooms = MeRoomsFact.Unknown))
        assertEquals(MeRowValue.EMPTY, unknown.advanced.row(MeRowId.ROOMS).value)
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
            project(normal().copy(widgetCount = 0)).primary.row(MeRowId.WIDGETS).value,
        )
        assertEquals(
            MeRowValue("已添加 1 个", MeValueTone.OK),
            project(normal().copy(widgetCount = 1)).primary.row(MeRowId.WIDGETS).value,
        )
        assertEquals(
            MeRowValue("已添加 3 个", MeValueTone.OK),
            project(normal().copy(widgetCount = 3)).primary.row(MeRowId.WIDGETS).value,
        )
    }

    @Test
    fun `同步文案只去掉前缀_异常文案原样保留`() {
        assertEquals(
            MeRowValue("今天 12:00", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "上次同步 今天 12:00")).primary.row(MeRowId.ACCOUNT).value,
        )
        assertEquals(
            MeRowValue("尚未同步", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "尚未同步")).primary.row(MeRowId.ACCOUNT).value,
        )
        assertEquals(
            MeRowValue("课表缓存损坏，请重新同步", MeValueTone.NORMAL),
            project(normal().copy(lastSyncText = "课表缓存损坏，请重新同步")).primary.row(MeRowId.ACCOUNT).value,
        )
    }

    @Test
    fun `已知有新版本时关于行提示有新版本_默认不提示`() {
        assertEquals(
            MeRowValue("有新版本", MeValueTone.WARN),
            project(normal().copy(hasUpdate = true)).primary.row(MeRowId.ABOUT).value,
        )
        assertEquals(
            MeRowValue.EMPTY,
            project(normal().copy(hasUpdate = false)).primary.row(MeRowId.ABOUT).value,
        )
    }

    @Test
    fun `学期周数未知时不硬塞零周`() {
        assertEquals(
            MeRowValue.EMPTY,
            project(normal().copy(maxWeek = 0)).primary.row(MeRowId.TIMETABLE).value,
        )
    }

    @Test
    fun `图书馆座位行按超星会话事实给出状态_未知时留空`() {
        assertEquals(
            MeRowValue.EMPTY,
            project(normal()).primary.row(MeRowId.SEAT).value,
        )
        assertEquals(
            MeRowValue("未登录", MeValueTone.NORMAL),
            project(normal().copy(seat = MeSeatFact.NOT_LOGGED_IN)).primary.row(MeRowId.SEAT).value,
        )
        assertEquals(
            MeRowValue("已登录", MeValueTone.OK),
            project(normal().copy(seat = MeSeatFact.CONNECTED)).primary.row(MeRowId.SEAT).value,
        )
        assertEquals(
            MeRowValue("已过期", MeValueTone.WARN),
            project(normal().copy(seat = MeSeatFact.EXPIRED)).primary.row(MeRowId.SEAT).value,
        )
    }
}
