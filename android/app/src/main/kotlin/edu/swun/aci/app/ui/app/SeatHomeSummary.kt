package edu.swun.aci.app.ui.app

/** 首页已确认预约摘要的一条已订时段（只含状态为已预约的段）。 */
data class SeatHomeItem(
    val areaName: String,
    val seat: String,
    val timeRange: String,
)

/** 首页「图书馆」快捷入口的已确认摘要；部分成功只显示已订时段。 */
data class SeatHomeSummary(
    val dateText: String,
    val items: List<SeatHomeItem>,
)
