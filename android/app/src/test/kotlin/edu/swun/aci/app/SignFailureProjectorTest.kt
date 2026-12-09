package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 签到失败投影（#222 / #223）。
 *
 * 只断言投影出口：单条文案 / 按钮、六类原因的按钮映射、多条列表按上课时间排序、
 * 最急一条按最早到期、计数与去重、阻塞隐藏、已解决 / 过期 / 手动测试过滤。
 * Compose 的渲染不在这里测。
 */
class SignFailureProjectorTest {

    private val now = 1_766_000_000_000L

    private fun failure(
        activityId: String = "act-1",
        courseName: String = "计算机组成原理(02)",
        roomName: String = "BX-109",
        courseTime: String = "08:30-10:05",
        reason: SignFailureReason = SignFailureReason.OUT_OF_SCOPE,
        status: SignFailureStatus = SignFailureStatus.OPEN,
        source: SignFailureSource = SignFailureSource.AUTO,
        occurredAt: Long = now - 60_000,
        expiresAt: Long = now + 600_000,
        detail: String = "status=200 code=500 allow=NOT_IN_SCOPE",
        prompted: Boolean = false,
    ): SignFailure = SignFailure(
        activityId = activityId,
        courseName = courseName,
        roomName = roomName,
        courseTime = courseTime,
        occurredAtEpochMillis = occurredAt,
        expiresAtEpochMillis = expiresAt,
        reason = reason,
        detail = detail,
        status = status,
        source = source,
        prompted = prompted,
    )

    private fun project(
        failures: List<SignFailure>,
        blocked: Boolean = false,
        at: Long = now,
    ): SignFailureProjection = SignFailureProjector.project(
        SignFailureFacts(
            failures = failures,
            nowEpochMillis = at,
            dutyBlocked = blocked,
            isForeground = true,
        ),
    )

    @Test
    fun singleOutOfScopeShowsHeadlineHandleAndManualAction() {
        val projection = project(listOf(failure()))

        val home = projection.home
        assertTrue(home.visible)
        assertTrue("未阻塞且有未解决失败时大卡必须变浅红", home.highlighted)
        assertTrue(home.showHandle)
        assertEquals(1, home.count)
        assertEquals("1 节课没签上 · 位置不在范围", home.headline)
        assertEquals("位置不在范围", home.summaryReason)
        assertNull(home.detailLine)
        assertEquals("act-1", home.mostUrgent?.activityId)

        val dialog = projection.dialog!!
        assertEquals("签到失败", dialog.title)
        assertEquals("计算机组成原理(02)", dialog.courseName)
        assertEquals("08:30-10:05", dialog.courseTime)
        assertEquals("BX-109", dialog.roomName)
        assertEquals("教务认为提交的位置不在签到范围内", dialog.reasonText)
        assertEquals("status=200 code=500 allow=NOT_IN_SCOPE", dialog.detail)
        assertEquals("赶紧去教室签到吧！", dialog.primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, dialog.primaryAction)
        assertEquals("知道了", dialog.secondaryLabel)
        assertEquals(SignFailureAction.DISMISS, dialog.secondaryAction)
    }

    @Test
    fun unconfiguredRoomWithBlankNameOffersSignInInsteadOfPicker() {
        val blank = project(
            listOf(failure(reason = SignFailureReason.UNCONFIGURED_ROOM, roomName = "")),
        ).dialog!!
        assertEquals("教室名为空时没有可选点的名字", "赶紧去教室签到吧！", blank.primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, blank.primaryAction)

        val named = project(
            listOf(failure(reason = SignFailureReason.UNCONFIGURED_ROOM, roomName = "BX-109")),
        ).dialog!!
        assertEquals("去选点", named.primaryLabel)
        assertEquals(SignFailureAction.OPEN_ROOM_PICKER, named.primaryAction)
    }

    @Test
    fun sixReasonsPickTheRightPrimaryAndSecondaryActions() {
        fun dialogOf(reason: SignFailureReason): SignFailureDialogState {
            val dialog = project(listOf(failure(reason = reason))).dialog
            checkNotNull(dialog) { "六类原因都应能投影出单条卡片：" + reason }
            return dialog
        }

        val outOfScope = dialogOf(SignFailureReason.OUT_OF_SCOPE)
        assertEquals("赶紧去教室签到吧！", outOfScope.primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, outOfScope.primaryAction)
        assertEquals("知道了", outOfScope.secondaryLabel)

        val room = dialogOf(SignFailureReason.UNCONFIGURED_ROOM)
        assertEquals("这间教室还没绑定位置", room.reasonText)
        assertEquals("去选点", room.primaryLabel)
        assertEquals(SignFailureAction.OPEN_ROOM_PICKER, room.primaryAction)
        assertEquals(SignFailureAction.DISMISS, room.secondaryAction)

        val signType = dialogOf(SignFailureReason.UNSUPPORTED_SIGN_TYPE)
        assertEquals("老师发起的签到方式你还没允许", signType.reasonText)
        assertEquals("去设置", signType.primaryLabel)
        assertEquals(SignFailureAction.OPEN_SETTINGS, signType.primaryAction)

        val unknownStatus = dialogOf(SignFailureReason.UNKNOWN_STATUS)
        assertEquals("没法确认这次签上没", unknownStatus.reasonText)
        assertEquals("立即重试值守", unknownStatus.primaryLabel)
        assertEquals(SignFailureAction.RETRY_DUTY, unknownStatus.primaryAction)
        assertEquals("赶紧去教室签到吧！", unknownStatus.secondaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, unknownStatus.secondaryAction)

        val expired = dialogOf(SignFailureReason.ACTIVITY_EXPIRED)
        assertEquals("这次签到已经结束了", expired.reasonText)
        assertEquals("知道了", expired.primaryLabel)
        assertEquals(SignFailureAction.DISMISS, expired.primaryAction)
        assertNull("活动已结束不提供帮忙不上的按钮", expired.secondaryLabel)
        assertNull(expired.secondaryAction)

        val serverUnknown = dialogOf(SignFailureReason.UNKNOWN_SERVER_REASON)
        assertEquals("教务没说明原因", serverUnknown.reasonText)
        assertEquals("赶紧去教室签到吧！", serverUnknown.primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, serverUnknown.primaryAction)
        assertEquals("立即重试值守", serverUnknown.secondaryLabel)
        assertEquals(SignFailureAction.RETRY_DUTY, serverUnknown.secondaryAction)
    }

    @Test
    fun listRowsUseShortLabelsAndKeepOneActionPerRow() {
        val projection = project(
            listOf(
                failure(activityId = "scope", reason = SignFailureReason.OUT_OF_SCOPE),
                failure(activityId = "room", reason = SignFailureReason.UNCONFIGURED_ROOM),
                failure(activityId = "type", reason = SignFailureReason.UNSUPPORTED_SIGN_TYPE),
                failure(activityId = "unknown", reason = SignFailureReason.UNKNOWN_STATUS),
                failure(activityId = "server", reason = SignFailureReason.UNKNOWN_SERVER_REASON),
            ),
        )

        val byId = projection.list.rows.associateBy { it.activityId }
        assertEquals("去签到", byId.getValue("scope").primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, byId.getValue("scope").primaryAction)
        assertEquals("去选点", byId.getValue("room").primaryLabel)
        assertEquals(SignFailureAction.OPEN_ROOM_PICKER, byId.getValue("room").primaryAction)
        assertEquals("去设置", byId.getValue("type").primaryLabel)
        assertEquals(SignFailureAction.OPEN_SETTINGS, byId.getValue("type").primaryAction)
        assertEquals("立即重试值守", byId.getValue("unknown").primaryLabel)
        assertEquals(SignFailureAction.RETRY_DUTY, byId.getValue("unknown").primaryAction)
        assertEquals("去签到", byId.getValue("server").primaryLabel)
        assertEquals(SignFailureAction.OPEN_JWC, byId.getValue("server").primaryAction)
        assertEquals("都知道了", projection.list.dismissLabel)
    }

    @Test
    fun listIsOrderedByCourseStartNotByExpiry() {
        val projection = project(
            listOf(
                // 到期最早的是 08:30 的课，但它不是列表第一行；列表只看上课时间。
                failure(
                    activityId = "late-course",
                    courseName = "高等数学",
                    courseTime = "14:00-15:35",
                    expiresAt = now + 60_000,
                ),
                failure(
                    activityId = "early-course",
                    courseName = "大学英语",
                    courseTime = "08:30-10:05",
                    expiresAt = now + 900_000,
                ),
                failure(
                    activityId = "middle-course",
                    courseName = "线性代数",
                    courseTime = "10:20-11:55",
                    expiresAt = now + 300_000,
                ),
            ),
        )

        assertEquals(
            listOf("early-course", "middle-course", "late-course"),
            projection.list.rows.map { it.activityId },
        )
        assertEquals(
            "最急一条仍按最早到期单独选，不混进列表排序",
            "late-course",
            projection.home.mostUrgent?.activityId,
        )
    }

    @Test
    fun multipleFailuresCountAndPointAtMostUrgent() {
        val projection = project(
            listOf(
                failure(activityId = "later", courseName = "高等数学", expiresAt = now + 900_000),
                failure(activityId = "sooner", courseName = "大学英语", expiresAt = now + 120_000),
            ),
        )

        val home = projection.home
        assertTrue(home.visible)
        assertEquals(2, home.count)
        assertEquals("2 节课没签上", home.headline)
        assertEquals("最急：大学英语 · 位置不在范围", home.detailLine)
        assertEquals("sooner", home.mostUrgent?.activityId)
        assertEquals("本票单条卡片取最急一条", "sooner", projection.dialog?.activityId)
        assertEquals("今天 2 节课没签上", projection.list.title)
        assertEquals(2, projection.list.count)
        assertEquals("角标带条数，与标题一起交叉淡入（#240）", "签到失败 · 2 条", projection.list.kicker)
        assertEquals("已补签成功", projection.list.resolvedMessage)
    }

    @Test
    fun sameActivityCountsOnceAndLatestRecordWins() {
        val projection = project(
            listOf(
                failure(activityId = "act-1", detail = "status=500 code=500", occurredAt = now - 120_000),
                failure(activityId = "act-1", detail = "status=502 code=502", occurredAt = now - 60_000),
                failure(activityId = "act-2", courseName = "大学物理", courseTime = "10:20-11:55"),
            ),
        )

        assertEquals("同一活动重试算 1 条", 2, projection.home.count)
        assertEquals(listOf("act-1", "act-2"), projection.list.rows.map { it.activityId })
        assertEquals(
            "同一活动保留最新一条的技术细节",
            "status=502 code=502",
            projection.list.rows.first { it.activityId == "act-1" }.detail,
        )
    }

    @Test
    fun blockedHidesLayerButKeepsUnresolvedCount() {
        val projection = project(listOf(failure()), blocked = true)

        val home = projection.home
        assertFalse(home.visible)
        assertFalse("阻塞时大卡不能因失败变红", home.highlighted)
        assertFalse("阻塞时不能给出「去处理」", home.showHandle)
        assertNull(home.headline)
        assertNull(home.detailLine)
        assertNull(home.summaryReason)
        assertNull(projection.dialog)
        assertEquals("事实还在，阻塞解除后应重新出现", 1, home.count)
        assertEquals(1, projection.list.count)
    }

    @Test
    fun unblockingBringsSameFailureBack() {
        val failures = listOf(failure())
        assertFalse(project(failures, blocked = true).home.visible)
        assertTrue("阻塞解除后未解决失败重新出现", project(failures, blocked = false).home.visible)
    }

    @Test
    fun resolvedExpiredAndManualTestAreFilteredOut() {
        val projection = project(
            listOf(
                failure(activityId = "open"),
                failure(activityId = "resolved", status = SignFailureStatus.RESOLVED),
                failure(activityId = "expired", status = SignFailureStatus.EXPIRED),
                failure(activityId = "expired-by-time", expiresAt = now - 1),
                failure(activityId = "manual", source = SignFailureSource.MANUAL_TEST),
            ),
        )

        assertEquals(1, projection.home.count)
        assertEquals(listOf("open"), projection.list.rows.map { it.activityId })
        assertFalse(projection.list.rows.any { it.activityId == "resolved" })
        assertFalse(projection.list.rows.any { it.activityId == "expired" })
        assertFalse(projection.list.rows.any { it.activityId == "expired-by-time" })
        assertFalse(projection.list.rows.any { it.activityId == "manual" })
    }

    @Test
    fun expiresAtBoundaryIsHidden() {
        val atBoundary = project(listOf(failure(expiresAt = now)), at = now)
        assertFalse("now == expiresAt 视为已过期", atBoundary.home.visible)
        assertEquals(0, atBoundary.home.count)
        assertNull(atBoundary.dialog)
        assertTrue(atBoundary.list.rows.isEmpty())
    }

    @Test
    fun emptyFactsHideEverything() {
        val projection = project(emptyList())
        assertFalse(projection.home.visible)
        assertFalse(projection.home.highlighted)
        assertEquals(0, projection.home.count)
        assertNull(projection.home.headline)
        assertNull(projection.dialog)
        assertEquals("", projection.list.title)
        assertTrue(projection.list.rows.isEmpty())
    }

    @Test
    fun openListUpdatesWhileRowsRemainAndClosesWhenAllResolved() {
        val rows = project(
            listOf(
                failure(activityId = "a"),
                failure(activityId = "b", courseName = "大学物理", courseTime = "10:20-11:55"),
            ),
        ).list.rows

        assertEquals(
            "卡片没开着时不能凭空关窗或提示",
            SignFailureListTransition.IGNORE,
            SignFailureListPolicy.transition(open = false, rows = rows, resolvedSinceShown = true),
        )
        assertEquals(
            "还有一条未解决时只就地刷新，不关窗",
            SignFailureListTransition.UPDATE,
            SignFailureListPolicy.transition(open = true, rows = rows, resolvedSinceShown = false),
        )
        assertEquals(
            "某一条补签成功 / 过期只从列表移除它，剩余行继续显示",
            SignFailureListTransition.UPDATE,
            SignFailureListPolicy.transition(open = true, rows = rows.take(1), resolvedSinceShown = false),
        )
        assertEquals(
            "全部补签成功才关窗并提示「已补签成功」",
            SignFailureListTransition.ALL_RESOLVED,
            SignFailureListPolicy.transition(open = true, rows = emptyList(), resolvedSinceShown = true),
        )
        assertEquals(
            "活动过期 / 到期过滤导致行变空：只静默关窗，不冒充补签成功",
            SignFailureListTransition.ALL_EXPIRED,
            SignFailureListPolicy.transition(open = true, rows = emptyList(), resolvedSinceShown = false),
        )
    }

    @Test
    fun listTransitionDistinguishesResolvedFromExpired() {
        // 行变空且事实为 EXPIRED：不提示「已补签成功」。
        val expired = listOf(
            failure(activityId = "a", status = SignFailureStatus.EXPIRED),
        )
        assertEquals(
            SignFailureListTransition.ALL_EXPIRED,
            SignFailureListPolicy.transition(
                open = true,
                rows = emptyList(),
                resolvedSinceShown = SignFailureResolutionNoticePolicy.resolvedSince(
                    previousActivityIds = setOf("a"),
                    facts = expired,
                ),
            ),
        )
        // 行变空且事实为 RESOLVED：提示「已补签成功」。
        val resolved = listOf(
            failure(activityId = "a", status = SignFailureStatus.RESOLVED),
        )
        assertEquals(
            SignFailureListTransition.ALL_RESOLVED,
            SignFailureListPolicy.transition(
                open = true,
                rows = emptyList(),
                resolvedSinceShown = SignFailureResolutionNoticePolicy.resolvedSince(
                    previousActivityIds = setOf("a"),
                    facts = resolved,
                ),
            ),
        )
        // 到期过滤（仍 OPEN 但过了 expiresAt）：同样不提示。
        val timedOut = listOf(failure(activityId = "a", expiresAt = now - 1))
        assertEquals(
            SignFailureListTransition.ALL_EXPIRED,
            SignFailureListPolicy.transition(
                open = true,
                rows = emptyList(),
                resolvedSinceShown = SignFailureResolutionNoticePolicy.resolvedSince(
                    previousActivityIds = setOf("a"),
                    facts = timedOut,
                ),
            ),
        )
    }

    @Test
    fun courseStartMinutesParsesSortKeyAndRejectsGarbage() {
        assertEquals(510, SignFailureProjector.courseStartMinutes("08:30-10:05"))
        assertEquals(0, SignFailureProjector.courseStartMinutes("00:00"))
        assertEquals(23 * 60 + 59, SignFailureProjector.courseStartMinutes("23:59-23:59"))
        assertNull(SignFailureProjector.courseStartMinutes(""))
        assertNull(SignFailureProjector.courseStartMinutes("上午"))
        assertNull(SignFailureProjector.courseStartMinutes("25:00-26:00"))
    }

    // ------------------------------------------------------------ 生命周期（#225）

    @Test
    fun newFailureIsPromptableButAlreadyPromptedIsNot() {
        val unprompted = listOf(failure(activityId = "new"))
        assertEquals(
            listOf("new"),
            SignFailurePromptPolicy.pendingActivityIds(unprompted, nowEpochMillis = now, dutyBlocked = false),
        )
        assertTrue(
            "已经弹过窗的失败重启后不能重复弹",
            SignFailurePromptPolicy
                .pendingActivityIds(
                    listOf(failure(activityId = "old", prompted = true)),
                    nowEpochMillis = now,
                    dutyBlocked = false,
                )
                .isEmpty(),
        )
    }

    @Test
    fun blockedDutyHidesFailureAndDefersPromptUntilCleared() {
        val failures = listOf(failure(activityId = "new"))
        assertTrue(
            "大卡被阻塞时先不弹失败",
            SignFailurePromptPolicy.pendingActivityIds(failures, nowEpochMillis = now, dutyBlocked = true).isEmpty(),
        )
        assertEquals(
            "阻塞解除后同一份事实重新参与自动弹窗",
            listOf("new"),
            SignFailurePromptPolicy.pendingActivityIds(failures, nowEpochMillis = now, dutyBlocked = false),
        )
    }

    @Test
    fun manualAndExpiredFailuresAreNeverPrompted() {
        val failures = listOf(
            failure(activityId = "manual", source = SignFailureSource.MANUAL_TEST),
            failure(activityId = "expired", expiresAt = now),
            failure(activityId = "resolved", status = SignFailureStatus.RESOLVED),
        )
        assertTrue(
            SignFailurePromptPolicy.pendingActivityIds(failures, nowEpochMillis = now, dutyBlocked = false).isEmpty(),
        )
    }

    @Test
    fun resolutionNoticeOnlyForResolvedNotExpiredOrCrossDay() {
        val previous = setOf("gone", "still-there")

        assertTrue(
            "上一次可见的失败变成 RESOLVED 时必须提示已补签成功",
            SignFailureResolutionNoticePolicy.resolvedSince(
                previous,
                listOf(failure(activityId = "gone", status = SignFailureStatus.RESOLVED)),
            ),
        )
        assertTrue(
            "仍然 OPEN 的失败（例如只是活动到期 / 跨天消失）不提示补签成功",
            !SignFailureResolutionNoticePolicy.resolvedSince(
                previous,
                listOf(failure(activityId = "gone", status = SignFailureStatus.EXPIRED)),
            ),
        )
        assertTrue(
            "跨天被清掉的旧记录不在今天的事实里，不能误报补签成功",
            !SignFailureResolutionNoticePolicy.resolvedSince(previous, emptyList()),
        )
        assertTrue(
            "第一次加载没有「上一次」，不能凭历史记录弹提示",
            !SignFailureResolutionNoticePolicy.resolvedSince(emptySet(), listOf(failure(status = SignFailureStatus.RESOLVED))),
        )
    }
}
