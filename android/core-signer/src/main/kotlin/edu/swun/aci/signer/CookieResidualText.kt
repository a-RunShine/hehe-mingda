package edu.swun.aci.signer

/**
 * Cookie 残留的日志片段：只记名字和位置，不记 Cookie 值、账号或密码。
 *
 * 事务的未提交退出日志与宿主的退出登录日志共用这一份格式化，
 * 两处输出的每个字都必须一致。
 */
object CookieResidualText {

    fun detail(residual: CookieClearOutcome.Residual): String {
        val names = residual.names.sorted().joinToString("、")
        val locations = residual.locations.joinToString("、")
        return when {
            names.isEmpty() && locations.isEmpty() -> "未注明位置"
            locations.isEmpty() -> names
            names.isEmpty() -> locations
            else -> names + "（" + locations + "）"
        }
    }
}
