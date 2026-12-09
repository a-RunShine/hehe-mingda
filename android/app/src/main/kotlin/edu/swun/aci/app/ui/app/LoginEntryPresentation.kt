package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.LoginFailureKind

/**
 * 独立登录页上「输入框红不红、官方校验入口出不出」的判定。
 *
 * 只有密码对不上才标红。人机校验、网络和接口异常标红，等于让人去改一个可能正确的密码。
 */
object LoginEntryPresentation {

    const val PHASE_AUTHENTICATING = "登录中"
    const val PHASE_SEMESTER = "正在拉取本学期课表"
    const val OFFICIAL_ACTION = "前往官方页面完成验证"

    fun marksCredentialFields(kind: LoginFailureKind?): Boolean =
        kind == LoginFailureKind.WRONG_CREDENTIALS

    /** 只有瑞数通行证拦住、需要人机校验时，才在报错下面给出官方页面入口。 */
    fun showsOfficialVerification(kind: LoginFailureKind?): Boolean =
        kind == LoginFailureKind.RUSHI_BLOCKED

    /** 登录页自己的句子不带行话；先收拢复合词避免叠成「官方官方」，再替换单个词。 */
    fun scrub(text: String): String = text
        .replace("打开教务官方登录页", OFFICIAL_ACTION)
        .replace("打开官方教务登录页", OFFICIAL_ACTION)
        .replace("教务官方", "官方")
        .replace("官方教务", "官方")
        .replace("教务侧", "服务端")
        .replace("教务", "官方")
        .replace("学号", "账号")
}
