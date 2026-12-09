package edu.swun.aci.campus

import edu.swun.aci.signer.session.CampusSession

/**
 * `:core-campus` 的入口。校车 board 与来源解析已落在 `edu.swun.aci.campus.bus`；
 * 空教室 / 成绩 / 校历由后续票继续填充。
 *
 * 本文件同时钉住一条允许的跨模块依赖：新模块只认 [CampusSession] 这一道会话接缝。
 */
class CampusModule(private val session: CampusSession) {

    companion object {
        const val NAME: String = "core-campus"
    }
}
