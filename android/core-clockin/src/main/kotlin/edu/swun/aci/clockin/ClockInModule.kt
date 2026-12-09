package edu.swun.aci.clockin

import edu.swun.aci.signer.session.CampusSession

/**
 * `:core-clockin` 的占位入口：晚打卡值守与首页双值守看板由后续票填充。
 *
 * 这里只依赖 `CampusSession` 的公开接口，不 import 课堂编排、窗口会话或签到配置。
 */
class ClockInModule(private val session: CampusSession) {

    companion object {
        const val NAME: String = "core-clockin"
    }
}
