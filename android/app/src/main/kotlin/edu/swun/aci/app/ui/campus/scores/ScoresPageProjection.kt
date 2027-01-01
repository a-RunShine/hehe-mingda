package edu.swun.aci.app.ui.campus.scores

import androidx.compose.ui.graphics.Color
import edu.swun.aci.app.ui.app.AppPalette
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import java.time.Duration
import java.util.Locale

/**
 * 成绩页的**唯一一次**「board → 文案」映射（#353）。
 *
 * 页面不另算均分、学分或 90 分以上：这些数字只来自 [ScoreBoard]；这里只决定
 * 四态各自说什么、给什么动作、列表怎么排版。眼睛按钮只翻转 [ScoresPageUi.blurred]，
 * 不碰任何数字字段，也不回写 board。
 */
enum class ScoresPhase {
    LOADING,

    /** 已公布且有成绩，正常展示。 */
    CONTENT,

    /** 有旧数据但超过 TTL：展示旧值并标注「数据较旧」。 */
    STALE_CONTENT,

    /** 接口正常响应但本学期未出分：正常空态，不是失败。 */
    NOT_PUBLISHED,

    /** 从没同步过：空态 + 重新同步。 */
    NO_DATA,

    /** 本地缓存损坏：显式失败，重新同步会覆盖坏缓存。 */
    DATA_CORRUPT,

    /** 会话失效：统一验证卡。 */
    SESSION_EXPIRED,

    /** 网络 / 接口失败：重试。 */
    TRANSPORT_FAILED,
}

enum class ScoresActionKind {
    /** 未出分 → 订阅出分提醒。 */
    REMIND,

    /** 旧数据 → 刷新。 */
    REFRESH,

    /** 没数据 → 重新同步。 */
    SYNC,

    /** 会话失效 → 去验证。 */
    VERIFY,

    /** 网络失败 → 重试。 */
    RETRY,
}

data class ScoresAction(val kind: ScoresActionKind, val label: String)

data class ScoresChip(val id: String, val label: String, val selected: Boolean)

data class ScoresOverview(
    val average: String,
    val credits: String,
    val above90: String,
)

enum class ScoreTone {
    HIGH,
    MID,
    LOW,
    PENDING,
}

data class ScoreRow(
    val name: String,
    val meta: String,
    val credits: String,
    val score: String,
    val tone: ScoreTone,
)

data class ScoresPageUi(
    val chips: List<ScoresChip>,
    val phase: ScoresPhase,
    val overview: ScoresOverview?,
    /** 均分在 100 分里的占比，只用于概览卡的进度条；没有概览时为 null。 */
    val averageFraction: Float?,
    val rows: List<ScoreRow>,
    val emptyTitle: String?,
    val emptyBody: String?,
    val action: ScoresAction?,
    val notice: String?,
    val footer: String,
    val blurred: Boolean,
)

object ScoresPageProjector {

    const val FOOTER: String = "成绩来自教务系统，最终以教务处公布为准 · 点右上角眼睛可隐藏分数"

    private const val STALE_NOTICE: String = "数据较旧"

    fun project(
        readout: Readout<ScoreBoard>,
        terms: List<ScoreTerm>,
        selectedTermId: String,
        blurred: Boolean,
        refreshing: Boolean = false,
    ): ScoresPageUi {
        val chips = terms.map { ScoresChip(it.id, it.name, it.id == selectedTermId) }
        val board = when (readout) {
            is Readout.Fresh -> readout.value
            is Readout.Stale -> readout.value
            else -> null
        }
        if (refreshing) {
            // A cache miss or unpublished cache is not the result of the current request.
            if (board == null || board.term.id != selectedTermId || board.publishedCourses.isEmpty()) {
                return empty(
                    chips, ScoresPhase.LOADING, "正在读取本学期成绩",
                    "正在向教务查询，请稍候。", null, blurred,
                )
            }
            return fromBoard(
                board, chips, blurred, age = (readout as? Readout.Stale<ScoreBoard>)?.age,
            ).copy(notice = "正在更新 · 暂显示已保存成绩", action = null)
        }
        if (board != null && board.term.id != selectedTermId) {
            return empty(
                chips, ScoresPhase.TRANSPORT_FAILED, "成绩结果与所选学期不一致",
                "请重新查询当前学期。", ScoresAction(ScoresActionKind.RETRY, "重试"), blurred,
            )
        }
        return when (readout) {
            is Readout.Fresh -> fromBoard(readout.value, chips, blurred, age = null)
            is Readout.Stale -> fromBoard(readout.value, chips, blurred, age = readout.age)
            is Readout.Missing -> if (readout.reason == ReadoutReason.CORRUPT) {
                empty(
                    chips = chips,
                    phase = ScoresPhase.DATA_CORRUPT,
                    title = "本地成绩缓存损坏",
                    body = "重新同步会覆盖损坏的缓存，不会丢成绩。",
                    action = ScoresAction(ScoresActionKind.SYNC, "重新同步"),
                    blurred = blurred,
                )
            } else {
                empty(
                    chips = chips,
                    phase = ScoresPhase.NO_DATA,
                    title = "暂未同步到成绩数据",
                    body = "同步一次后就能看到本学期成绩",
                    action = ScoresAction(ScoresActionKind.SYNC, "重新同步"),
                    blurred = blurred,
                )
            }
            is Readout.Failed -> when (readout.reason) {
                ReadoutReason.SESSION -> empty(
                    chips = chips,
                    phase = ScoresPhase.SESSION_EXPIRED,
                    title = "需要重新验证校园账号",
                    body = "登录状态过期后，成绩需要重新验证才能读取。",
                    action = ScoresAction(ScoresActionKind.VERIFY, "去验证"),
                    blurred = blurred,
                )
                else -> empty(
                    chips = chips,
                    phase = ScoresPhase.TRANSPORT_FAILED,
                    title = "成绩没取到",
                    body = "网络或教务接口暂时不可用，稍后重试。",
                    action = ScoresAction(ScoresActionKind.RETRY, "重试"),
                    blurred = blurred,
                )
            }
        }
    }

    private fun fromBoard(
        board: ScoreBoard,
        chips: List<ScoresChip>,
        blurred: Boolean,
        age: Duration?,
    ): ScoresPageUi {
        val stale = age != null
        val notice = if (stale) STALE_NOTICE else null

        // 未公布 / 没有任何已公布课程都是正常空态：不显示 0 分概览。
        if (!board.published || board.publishedCourses.isEmpty()) {
            return empty(
                chips = chips,
                phase = ScoresPhase.NOT_PUBLISHED,
                title = "本学期成绩尚未公布",
                body = "老师还在录入，成绩公布后会出现在这里",
                action = if (stale) {
                    ScoresAction(ScoresActionKind.REFRESH, "刷新")
                } else {
                    ScoresAction(ScoresActionKind.REMIND, "出分后提醒我")
                },
                blurred = blurred,
                notice = notice,
            )
        }

        return ScoresPageUi(
            chips = chips,
            phase = if (stale) ScoresPhase.STALE_CONTENT else ScoresPhase.CONTENT,
            overview = ScoresOverview(
                average = board.average?.let(::averageText) ?: "—",
                credits = creditsNumber(board.totalCredits),
                above90 = board.above90.toString(),
            ),
            averageFraction = board.average?.let { (it / 100.0).coerceIn(0.0, 1.0).toFloat() },
            rows = board.courses.map(::rowOf),
            emptyTitle = null,
            emptyBody = null,
            action = if (stale) ScoresAction(ScoresActionKind.REFRESH, "刷新") else null,
            notice = notice,
            footer = FOOTER,
            blurred = blurred,
        )
    }

    private fun empty(
        chips: List<ScoresChip>,
        phase: ScoresPhase,
        title: String,
        body: String,
        action: ScoresAction?,
        blurred: Boolean,
        notice: String? = null,
    ): ScoresPageUi = ScoresPageUi(
        chips = chips,
        phase = phase,
        overview = null,
        averageFraction = null,
        rows = emptyList(),
        emptyTitle = title,
        emptyBody = body,
        action = action,
        notice = notice,
        footer = FOOTER,
        blurred = blurred,
    )

    private fun rowOf(course: ScoreCourse): ScoreRow {
        val score = course.score
        val grade = course.grade?.takeIf { it.isNotBlank() }
        val status = when {
            score != null && score >= 60.0 -> "已通过"
            score != null -> "未通过"
            grade != null -> if (isFailingGrade(grade)) "未通过" else "已通过"
            else -> "未出分"
        }
        val meta = listOfNotNull(course.category.takeIf { it.isNotBlank() }, status)
            .joinToString(" · ")
        return ScoreRow(
            name = course.name,
            meta = meta,
            credits = creditsText(course.credits),
            score = when {
                score != null -> scoreText(score)
                grade != null -> grade
                else -> "—"
            },
            tone = when {
                score != null -> scoreTone(score)
                grade != null -> if (isFailingGrade(grade)) ScoreTone.LOW else ScoreTone.MID
                else -> ScoreTone.PENDING
            },
        )
    }

    private fun isFailingGrade(grade: String): Boolean = grade.trim() in FAILING_GRADES

    private val FAILING_GRADES = setOf("不及格", "不合格", "未通过", "不通过", "F")
}

/** 分数档位：90 及以上、60–90、60 以下、未出分。 */
fun scoreTone(score: Double?): ScoreTone = when {
    score == null -> ScoreTone.PENDING
    score >= 90.0 -> ScoreTone.HIGH
    score < 60.0 -> ScoreTone.LOW
    else -> ScoreTone.MID
}

/** 分数档位只引用语义色；深浅两套由 [AppPalette] 给出。 */
fun scoreToneColor(tone: ScoreTone, palette: AppPalette): Color = when (tone) {
    ScoreTone.HIGH -> palette.status.ok
    ScoreTone.MID -> palette.surface.ink
    ScoreTone.LOW -> palette.status.bad
    ScoreTone.PENDING -> palette.surface.ink4
}

/** 防偷看只改显示：隐藏时用占位点替换，不参与任何计算。 */
fun maskedScore(text: String, hidden: Boolean): String = if (hidden) "•••" else text

/** 从校历或首页进入时默认落到当前学期；当前学期不在 chip 里时退回第一项。 */
fun defaultScoresTerm(terms: List<ScoreTerm>, currentTermId: String): ScoreTerm? =
    terms.firstOrNull { it.id == currentTermId } ?: terms.firstOrNull()

fun averageText(value: Double): String = String.format(Locale.US, "%.1f", value)

fun creditsText(credits: Double): String = "${creditsNumber(credits)} 学分"

fun creditsNumber(credits: Double): String =
    if (credits % 1.0 == 0.0) credits.toInt().toString() else oneDecimal(credits)

private fun scoreText(score: Double): String =
    if (score % 1.0 == 0.0) score.toInt().toString() else oneDecimal(score)

private fun oneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
