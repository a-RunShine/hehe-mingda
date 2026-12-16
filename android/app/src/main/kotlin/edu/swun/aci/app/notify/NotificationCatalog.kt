package edu.swun.aci.app.notify

import edu.swun.aci.app.AppIdentity
import edu.swun.aci.signer.RedactedSummary

/**
 * 五条通知渠道。渠道 ID 是系统里的偏好键，三个老 ID 保持原样。
 *
 * [audible] / [vibrates] 是 Android 8+ 建渠道时真正写进去的声音与振动。
 * 渠道一旦创建，这两项就归用户持有，后面再改只对新安装生效。
 */
enum class NotifyChannel(
    val channelId: String,
    val displayName: String,
    val channelDescription: String,
    val importance: Int,
    val audible: Boolean,
    val vibrates: Boolean,
) {
    RESIDENT(
        NotificationHelper.CHANNEL_FG_SERVICE_STATUS,
        "值守状态",
        "自动值守与课表同步的进度，静默、不响不震，原地刷新同一条",
        NotificationHelper.IMPORTANCE_FG_SERVICE_STATUS,
        audible = false,
        vibrates = false,
    ),
    SIGN_RESULT(
        NotificationHelper.CHANNEL_SIGN_RESULT,
        "签到结果",
        "签到成功、正在确认、自动重试、网络不可用，只进通知栏",
        NotificationHelper.IMPORTANCE_SCHEDULE_SUMMARY,
        audible = false,
        vibrates = false,
    ),
    GUARD_ACTION(
        NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
        "签到结果与告警",
        "漏签、登录失效、密码被拒等需要立刻知道的结果",
        NotificationHelper.IMPORTANCE_SIGN_RESULT_ALERT,
        audible = true,
        vibrates = true,
    ),
    DIGEST(
        NotificationHelper.CHANNEL_SCHEDULE_SUMMARY,
        "课表摘要",
        "早间课表加载完成与值守小结，静音",
        NotificationHelper.IMPORTANCE_SCHEDULE_SUMMARY,
        audible = false,
        vibrates = false,
    ),
    COURSE_FUN(
        NotificationHelper.CHANNEL_COURSE_FUN,
        "课表趣味播报",
        "课表洞察的娱乐播报，静音，没填学年学费就不发",
        NotificationHelper.IMPORTANCE_FG_SERVICE_STATUS,
        audible = false,
        vibrates = false,
    ),
    ;

    /**
     * 系统通知设置里显示的渠道名：前面带应用名，与桌面图标名保持一致。
     *
     * [displayName] 保持短名（渠道列表里本来就归在本应用下面）；真正写进
     * `NotificationChannel` 的是这一个，`ensureChannels` 只读它。
     */
    val systemDisplayName: String get() = AppIdentity.DISPLAY_NAME + " · " + displayName
}

enum class NotifyLink {
    NONE,
    TODAY,
    CREDENTIALS,
    PERMISSIONS,
    ROOM,
}

enum class NotifyGroup(val channel: NotifyChannel, val label: String) {
    RESIDENT(NotifyChannel.RESIDENT, "A · 常驻值守"),
    RESULT(NotifyChannel.SIGN_RESULT, "B · 签到结果"),
    BLOCK(NotifyChannel.GUARD_ACTION, "C · 需要处理 / 阻断"),
    ADVICE(NotifyChannel.GUARD_ACTION, "C · 需要处理 / 建议"),
    INFO(NotifyChannel.DIGEST, "D · 普通信息"),
    FUN(NotifyChannel.COURSE_FUN, "E · 趣味播报"),
}

data class NotifySpec(
    val id: String,
    val group: NotifyGroup,
    val title: String,
    val body: String,
    val forcePush: Boolean = false,
    val link: NotifyLink = NotifyLink.NONE,
)

data class RenderedNotification(val title: String, val body: String)

/**
 * 通知文案目录。与 `prototype-0.1.0` 标签里的 `notify.html`（页内版本 1.7.2）同为 5 通道 37 条。
 *
 * 第 37 条是瑞数拦截。页内版本号按规格保持 1.7.2，不另起 1.7.3。
 * 常驻三条是同一条前台通知的三种文案，共用一个 ID，不各发一条。
 */
object NotificationCatalog {

    const val DESIGN_VERSION = "1.7.2"

    val ALLOWED_VARS: Set<String> = setOf(
        "course", "room", "building", "time", "day", "week", "method", "allowed",
        "count", "total", "done", "attempts", "retry", "minutes", "battery",
        "cost", "amount", "percent", "slices", "share", "rest", "left", "leftSlices",
        "legs", "legParts", "distance", "note", "names", "reason",
    )

    const val VAR_TUITION_READY = "__tuition_ready"

    /**
     * 稳定 ID：键是条目 id，不是列表下标。往中间插一条不会把后面的 ID 全体平移。
     * 常驻三条共用前台通知的 1001。
     */
    private val STABLE_IDS: Map<String, Int> = mapOf(
        "guard_next" to 1001,
        "guard_signing" to 1001,
        "guard_paused" to 1001,
        "result_checking" to 1201,
        "result_confirmed" to 1202,
        "result_retrying" to 1203,
        "result_offline" to 1204,
        "result_missed" to 1205,
        "block_window_closing" to 1301,
        "block_verify_failed" to 1302,
        "block_page_unknown" to 1303,
        "block_rushi_blocked" to 1304,
        "block_session_stolen" to 1305,
        "block_room_unconfirmed" to 1306,
        "block_region_rejected" to 1307,
        "block_credential_rejected" to 1308,
        "advice_room_changed" to 1311,
        "advice_room_todo" to 1312,
        "advice_method_not_allowed" to 1313,
        "advice_permissions" to 1314,
        "advice_battery" to 1315,
        "advice_watchdog_recovered" to 1316,
        "advice_schedule_weekly" to 1317,
        "advice_schedule_makeup" to 1318,
        "info_guard_started" to 1401,
        "info_schedule_synced" to 1402,
        "info_relogin_ok" to 1403,
        "info_daily_digest" to 1404,
        "fun_peak_today" to 1501,
        "fun_daily_bar" to 1502,
        "fun_early_class_tax" to 1503,
        "fun_term_progress" to 1504,
        "fun_top_course" to 1505,
        "fun_same_building" to 1506,
        "fun_multi_building" to 1507,
        "fun_weekend_free" to 1508,
        "fun_streak" to 1509,
    )

    private val resident: List<NotifySpec> = listOf(
        NotifySpec(
            id = "guard_next",
            group = NotifyGroup.RESIDENT,
            title = "值守中 · 下一节 {time}",
            body = "{course} · {room} · 到点自动签",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "guard_signing",
            group = NotifyGroup.RESIDENT,
            title = "正在签 · {course}",
            body = "{method} · {room} · 等教务确认",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "guard_paused",
            group = NotifyGroup.RESIDENT,
            title = "自动值守已暂停 · 连不上教务",
            body = "重新登录或等网络恢复后，会自动继续",
            link = NotifyLink.CREDENTIALS,
        ),
    )

    private val result: List<NotifySpec> = listOf(
        NotifySpec(
            id = "result_checking",
            group = NotifyGroup.RESULT,
            title = "已提交 · 正在确认（180 秒）",
            body = "{course} · {room} · 等教务确认",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "result_confirmed",
            group = NotifyGroup.RESULT,
            title = "已签上 · 教务已确认",
            body = "{course} · 教务那边已经查到这条记录了",
        ),
        NotifySpec(
            id = "result_retrying",
            group = NotifyGroup.RESULT,
            title = "签到未成功 · 自动重试中（{retry}）",
            body = "提交的{method}签到被驳回，签到结束前会再试，先不用你动手",
        ),
        NotifySpec(
            id = "result_offline",
            group = NotifyGroup.RESULT,
            title = "签到没发出去 · 网络不可用",
            body = "Wi-Fi 和蜂窝都断了，这一轮没提交成功。恢复后自动重试",
        ),
        NotifySpec(
            id = "result_missed",
            group = NotifyGroup.RESULT,
            title = "漏签 · {course}",
            body = "{time} 那节已经过了签到时间，没能自动签上。请到记录日志查看，必要时到教务手动补签",
            link = NotifyLink.TODAY,
        ),
    )

    private val needAction: List<NotifySpec> = listOf(
        NotifySpec(
            id = "block_window_closing",
            group = NotifyGroup.BLOCK,
            title = "本次签到 2 分钟后结束 · 请手动签",
            body = "{course} 自动签了 {attempts} 次都没成功，现在只能你打开教务自己签",
            forcePush = true,
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "block_verify_failed",
            group = NotifyGroup.BLOCK,
            title = "确认异常 · 签了但教务没查到",
            body = "本地记了这条签到，教务那边没查到。已重试一次还是没查到，请打开教务核对",
            forcePush = true,
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "block_page_unknown",
            group = NotifyGroup.BLOCK,
            title = "签到页认不出 · 教务可能改版了",
            body = "进得去签到页，但找不到数字框和扫码入口，自动签到会一直空转",
            forcePush = true,
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "block_rushi_blocked",
            group = NotifyGroup.BLOCK,
            title = "教务安全校验没通过 · 自动值守已暂停",
            body = "本轮已尝试 {attempts} 次仍未放行。解锁手机、打开应用一次即可恢复",
            forcePush = true,
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "block_session_stolen",
            group = NotifyGroup.BLOCK,
            title = "登录已失效 · 自动值守已暂停",
            body = "登录过期了，或账号在别处登录把它顶掉了。重新登录一次即可继续；不是你操作的话，建议马上改密码",
            forcePush = true,
            link = NotifyLink.CREDENTIALS,
        ),
        NotifySpec(
            id = "block_room_unconfirmed",
            group = NotifyGroup.BLOCK,
            title = "地点未匹配 · 已拒绝自动签",
            body = "{room} 还没有手动绑定，按规则不自动签。请到「我的 › 教学楼位置」地图选点",
            forcePush = true,
            link = NotifyLink.ROOM,
        ),
        NotifySpec(
            id = "block_region_rejected",
            group = NotifyGroup.BLOCK,
            title = "签到被拒 · 位置不在签到范围内",
            body = "教务判定提交的位置不在范围内，这一节没签上，需要手动补",
            forcePush = true,
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "block_credential_rejected",
            group = NotifyGroup.BLOCK,
            title = "教务连接失败 · 自动值守已暂停",
            body = "账号或密码不对（可能改过密码），重新登录才能继续",
            link = NotifyLink.CREDENTIALS,
        ),
        NotifySpec(
            id = "advice_room_changed",
            group = NotifyGroup.ADVICE,
            title = "课表异动 · {day} {time} 换到 {room}",
            body = "{room} 还没定位，换过去就签不了。今晚先把它标到地图上",
            link = NotifyLink.ROOM,
        ),
        NotifySpec(
            id = "advice_room_todo",
            group = NotifyGroup.ADVICE,
            title = "{room} 要定位 · 影响 {time} 的课",
            body = "{course} 在这间教室，没定位就签不了",
            link = NotifyLink.ROOM,
        ),
        NotifySpec(
            id = "advice_method_not_allowed",
            group = NotifyGroup.ADVICE,
            title = "老师发起{method}签到 · 当前不允许",
            body = "你只勾了 {allowed}，这节不会自动签。手动处理或改设置",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "advice_permissions",
            group = NotifyGroup.ADVICE,
            title = "{count} 项权限未允许 · 可能漏签",
            body = "{names} 没开，后台可能被系统冻住",
            link = NotifyLink.PERMISSIONS,
        ),
        NotifySpec(
            id = "advice_battery",
            group = NotifyGroup.ADVICE,
            title = "电量 {battery}% · 值守可能中断",
            body = "没接充电器。系统低电量会冻结后台，接下来几节可能漏签",
        ),
        NotifySpec(
            id = "advice_watchdog_recovered",
            group = NotifyGroup.ADVICE,
            title = "值守中断 {minutes} 分钟 · 已恢复",
            body = "进程被系统冻结，{time} 自动恢复。建议允许应用自启动",
            link = NotifyLink.PERMISSIONS,
        ),
        NotifySpec(
            id = "advice_schedule_weekly",
            group = NotifyGroup.ADVICE,
            title = "课表异动 · 第 {week} 周起改单双周",
            body = "{day} {time} {course} 从下周起隔周上，自动值守按新周次运行",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "advice_schedule_makeup",
            group = NotifyGroup.ADVICE,
            title = "课表异动 · 补课 · {day} {time} 加一节",
            body = "{course} 补在 {room}，已定位 · 到点照常自动签",
            link = NotifyLink.TODAY,
        ),
    )

    private val info: List<NotifySpec> = listOf(
        NotifySpec(
            id = "info_guard_started",
            group = NotifyGroup.INFO,
            title = "今天 {count} 节课 · 自动值守已开启",
            body = "第 1 节 {time} {course} · 到点自动签到",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "info_schedule_synced",
            group = NotifyGroup.INFO,
            title = "课表已同步 · {note}",
            body = "共 {count} 个签到时间 · 明天 {time} 再同步",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "info_relogin_ok",
            group = NotifyGroup.INFO,
            title = "登录已过期 · 已自动重新登录",
            body = "登录到期后已经自动重新登录，自动值守没断",
        ),
        NotifySpec(
            id = "info_daily_digest",
            group = NotifyGroup.INFO,
            title = "今天 {done}/{total} 全部签上",
            body = "共 {count} 个签到时间 · 明细在记录日志",
            link = NotifyLink.TODAY,
        ),
    )

    private val funBroadcast: List<NotifySpec> = listOf(
        NotifySpec(
            id = "fun_peak_today",
            group = NotifyGroup.FUN,
            title = "今天最贵的一节在晚上 · ¥{cost}",
            body = "{time} {course} {slices} 小节，占掉今天学费的 {share}。上午合计 ¥{rest}",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_daily_bar",
            group = NotifyGroup.FUN,
            title = "今日价值条 · {count} 次课 ¥{cost}",
            body = "{legs} · 按金额降序，就是洞察页那张图",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_early_class_tax",
            group = NotifyGroup.FUN,
            title = "早八税 · {time} 那节 ¥{cost}",
            body = "一周 {count} 次早八：{legs}。钱在七点就开始扣了",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_term_progress",
            group = NotifyGroup.FUN,
            title = "这学期已消费 {percent}% · ¥{amount} / ¥{total}",
            body = "第 {count} 周：已上 {done} / {attempts} 小节（每周 {slices} 小节），剩 {left} 周 {leftSlices} 小节。",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_top_course",
            group = NotifyGroup.FUN,
            title = "最贵的一门 · {course} ¥{cost}",
            body = "一周 {count} 次、{slices} 小节，全学期 {attempts} 小节",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_same_building",
            group = NotifyGroup.FUN,
            title = "今天一栋楼搞定 · 全天 0 米",
            body = "{legs}，{count} 间教室同属{building}，换楼距离 0",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_multi_building",
            group = NotifyGroup.FUN,
            title = "明天要跑 {count} 栋楼 · {distance} 米",
            body = "{legs} · 相邻楼直线 {legParts}",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_weekend_free",
            group = NotifyGroup.FUN,
            title = "周末不花钱 · 0 节",
            body = "本周 {count} 次课、{slices} 小节，周六周日 0 节，学费暂停扣款",
            link = NotifyLink.TODAY,
        ),
        NotifySpec(
            id = "fun_streak",
            group = NotifyGroup.FUN,
            title = "连续 {count} 次按时到课 · 值 ¥{cost}",
            body = "签到记录里没有一次补签，这一周 {slices} 小节的钱一分没白交",
            link = NotifyLink.TODAY,
        ),
    )

    val ALL: List<NotifySpec> = resident + result + needAction + info + funBroadcast

    /**
     * 过程态条目：只更新那一条静默常驻状态条，不再各自独立发通知。
     *
     * 值守已启动、课表已同步、自动重新登录、常驻条三种正文都属于过程态；
     * 结果与异常（SIGN_RESULT / GUARD_ACTION）保留各自的通知。
     */
    val PROCESS_STATE_IDS: Set<String> = setOf(
        "guard_next",
        "guard_signing",
        "guard_paused",
        "info_guard_started",
        "info_schedule_synced",
        "info_relogin_ok",
    )

    /** 过程态一律落在同一条常驻状态条上：固定 ID 与固定静默渠道。 */
    const val STATUS_BAR_ID: Int = NotificationHelper.NOTIFICATION_ID_FG_SERVICE

    private val indexById: Map<String, NotifySpec> = ALL.associateBy { it.id }

    fun byId(id: String): NotifySpec? = indexById[id]

    fun of(group: NotifyGroup): List<NotifySpec> = ALL.filter { it.group == group }

    fun isProcessState(spec: NotifySpec): Boolean = spec.id in PROCESS_STATE_IDS

    /** 过程态不单独发通知，它们改的是同一条前台通知的正文。 */
    fun postsIndependently(spec: NotifySpec): Boolean = !isProcessState(spec)

    fun notificationId(spec: NotifySpec): Int =
        STABLE_IDS[spec.id] ?: error("未登记的 notificationId：" + spec.id)

    /** 过程态固定走静默常驻渠道；结果与异常继续走各自分组渠道。 */
    fun postingChannel(spec: NotifySpec): NotifyChannel =
        if (isProcessState(spec)) NotifyChannel.RESIDENT else spec.group.channel

    /** 真正投递时使用的通知 ID：过程态全部复用那一条常驻状态条的 ID。 */
    fun postingNotificationId(spec: NotifySpec): Int =
        if (isProcessState(spec)) STATUS_BAR_ID else notificationId(spec)

    fun rings(spec: NotifySpec): Boolean {
        val channel = postingChannel(spec)
        if (!channel.audible) return false
        return spec.forcePush || spec.group == NotifyGroup.BLOCK || spec.group == NotifyGroup.ADVICE
    }

    /**
     * 占位符 `{course}` 这种。
     *
     * 右花括号必须写成 `\}`。桌面 JDK 把单独的 `}` 当普通字符，安卓 ICU 会直接抛
     * PatternSyntaxException，同步就被收成「同步中断」。
     */
    private val PLACEHOLDER = Regex("\\{([a-zA-Z]+)\\}")

    fun placeholders(spec: NotifySpec): Set<String> =
        PLACEHOLDER.findAll(spec.title + " " + spec.body)
            .map { it.groupValues[1] }
            .toSet()

    fun render(spec: NotifySpec, vars: Map<String, String?>): RenderedNotification? {
        if (spec.group == NotifyGroup.FUN && vars[VAR_TUITION_READY] != "1") return null
        val missing = placeholders(spec).any { vars[it].isNullOrBlank() }
        if (missing) return null
        fun fill(raw: String): String = PLACEHOLDER.replace(raw) { match ->
            vars.getValue(match.groupValues[1]).orEmpty()
        }
        return RenderedNotification(
            title = RedactedSummary.scrub(fill(spec.title)),
            body = RedactedSummary.scrub(fill(spec.body)),
        )
    }
}
