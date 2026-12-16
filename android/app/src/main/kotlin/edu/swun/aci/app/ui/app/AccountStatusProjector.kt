package edu.swun.aci.app.ui.app

/**
 * 「账号状态页」（Spec #41）：已登录用户在「我的」点「教务账号」后进入的二级页面。
 *
 * 它只读账号状态事实（姓名、学号、连接状态、上次同步时间）并向外抛三个动作；
 * 不是登录页，只有「重新验证密码」才进入登录表单。这里把事实到四行展示值的投影
 * 做成纯函数，页面只负责画，JVM 单测直接断言。
 */
data class AccountStatusFacts(
    val studentName: String,
    val studentId: String,
    val syncing: Boolean,
    val dutyEnabled: Boolean,
    val lastSyncText: String,
)

data class AccountStatusField(
    val label: String,
    val value: String,
    val tone: MeValueTone,
)

data class AccountStatusProjection(
    val fields: List<AccountStatusField>,
    val syncing: Boolean,
)

object AccountStatusProjector {

    fun project(facts: AccountStatusFacts): AccountStatusProjection {
        val connection = when {
            facts.syncing -> AccountStatusField("连接状态", "正在同步…", MeValueTone.LIVE)
            facts.dutyEnabled -> AccountStatusField("连接状态", "已连接", MeValueTone.OK)
            else -> AccountStatusField("连接状态", "自动值守已关闭", MeValueTone.WARN)
        }
        return AccountStatusProjection(
            fields = listOf(
                AccountStatusField(
                    label = "当前绑定姓名",
                    value = facts.studentName.ifBlank { "教务还没返回姓名" },
                    tone = if (facts.studentName.isBlank()) MeValueTone.NORMAL else MeValueTone.OK,
                ),
                AccountStatusField(
                    label = "学号",
                    value = facts.studentId.ifBlank { "未记录" },
                    tone = MeValueTone.NORMAL,
                ),
                connection,
                AccountStatusField(
                    label = "上次同步课表时间",
                    value = if (facts.syncing) {
                        "正在同步…"
                    } else {
                        MeRowProjector.syncValue(facts.lastSyncText).ifBlank { "尚未同步" }
                    },
                    tone = MeValueTone.NORMAL,
                ),
            ),
            syncing = facts.syncing,
        )
    }
}
