package edu.swun.aci.clockin.home

import java.time.format.DateTimeFormatter

/**
 * 首页五图标坞的纯投影（#356）。
 *
 * 顺序固定、单行五等分。副文案只来自只读事实：
 *  - 校车：下一班剩余分钟，收班后写明日首班；
 *  - 校历：统一教学周；
 *  - 空教室 / 成绩 / 一卡通：只放入口，不编造实时数字；
 */
object HomeQuickDock {

    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    val ORDER: List<DockId> = listOf(
        DockId.BUS,
        DockId.ROOMS,
        DockId.SCORES,
        DockId.CALENDAR,
        DockId.CARD,
        DockId.EXAMS,
    )

    fun project(facts: HomeDockFacts): List<HomeDockItem> = ORDER.map { id ->
        when (id) {
            DockId.BUS -> HomeDockItem(
                id = id,
                label = "校车",
                subtitle = busSubtitle(facts),
            )
            DockId.ROOMS -> HomeDockItem(
                id = id,
                label = "空教室",
                subtitle = "找空教室",
            )
            DockId.SCORES -> HomeDockItem(
                id = id,
                label = "成绩",
                subtitle = "查成绩",
            )
            DockId.CALENDAR -> HomeDockItem(
                id = id,
                label = "校历",
                subtitle = facts.calendarWeek?.let { "第" + it + "周" } ?: "未同步",
            )
            DockId.CARD -> HomeDockItem(
                id = id,
                label = "一卡通",
                subtitle = "查余额",
                enabled = true,
                fetches = false,
            )
            DockId.EXAMS -> HomeDockItem(
                id = id,
                label = "期末考试",
                subtitle = "看安排",
                enabled = true,
                fetches = false,
            )
        }
    }

    private fun busSubtitle(facts: HomeDockFacts): String {
        val board = facts.bus ?: return "看时刻"
        board.next?.let { next ->
            return if (next.minutesLeft <= 0) "即将发车" else next.minutesLeft.toString() + " 分钟后"
        }
        board.tomorrowFirst?.let { tomorrow ->
            return "明日" + tomorrow.time.format(HHMM)
        }
        return "看时刻"
    }
}
