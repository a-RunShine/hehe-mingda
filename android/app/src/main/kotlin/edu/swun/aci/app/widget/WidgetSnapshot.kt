package edu.swun.aci.app.widget

/**
 * 桌面组件要画的那一屏。
 *
 * 文案在写入时就定稿：渲染器不再自己判断「这节签了没有」，
 * 否则桌面和应用里会出现两套口径。
 */
enum class WidgetTone { OK, LIVE, WARN, BAD, IDLE }

enum class WidgetKind {
    /** 自动值守关着：签到版要说「现在没人替你签」，不能接着画漏签。 */
    SERVICE_OFF,

    /** 还没登录，或登录了但课表还没同步。不能拿别人的课表充数。 */
    NO_DATA,

    /** 下一节的可签时段还没开。 */
    BEFORE_WINDOW,

    /** 正处在可签时段里。 */
    IN_WINDOW,

    /** 这一节已经签上，或今天的课都结束了。 */
    SIGNED,

    /** 今天已经过完，而且有的课没有签上。 */
    REQUIRED,

    /** 课表同步过了，但今天没有课。 */
    NO_CLASS,
}

/** 右栏一行的时间位置。已签与漏签都落在 [PAST]，靠 [WidgetCourse.signed] 分开。 */
enum class RowState { PAST, CURRENT, NEXT, FUTURE }

data class WidgetCourse(
    val start: String,
    val name: String,
    val nameShort: String? = null,
    val room: String = "",
    /** 节次，如「第 1 节」「第 1-2 节」。不要从 [key] 里拆，key 是「开始时刻|课程名」。 */
    val period: String = "",
    val key: String = "",
    val state: RowState = RowState.FUTURE,
    /** 来自已签记录，不是按时间猜的。 */
    val signed: Boolean = false,
)

data class WidgetStatus(
    val kind: WidgetKind,
    val tone: WidgetTone,
    val label: String,
    val bigNumber: String = "",
    val prefix: String? = null,
    val unit: String = "",
    val title: String = "",
    val titleShort: String? = null,
    val room: String = "",
    val period: String = "",
    val subTitle: String? = null,
    val ringProgress: Int = 0,
) {
    /** 空态没有课程行，主区只剩「为什么是空的」。 */
    val isEmpty: Boolean
        get() = kind == WidgetKind.NO_CLASS ||
            kind == WidgetKind.NO_DATA ||
            kind == WidgetKind.SERVICE_OFF ||
            title.isBlank()
}

data class WidgetSnapshot(
    val status: WidgetStatus,
    val today: List<WidgetCourse> = emptyList(),
    val todayCount: Int = 0,
    val signedCount: Int = 0,
    val rightHeader: String = "今日课程",
    val updatedAt: Long = 0L,
    /** TalkBack 读整张卡。位图点不进每一行，所以把每一行都写进这一句。 */
    val spoken: String = "",
) {
    val ringCaption: String
        get() = if (todayCount > 0) "$signedCount/$todayCount" else "—"
}
