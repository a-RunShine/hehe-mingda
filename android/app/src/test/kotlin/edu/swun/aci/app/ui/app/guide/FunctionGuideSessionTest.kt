package edu.swun.aci.app.ui.app.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 功能引导的外部缝：给定一组事实与一连串动作，断言「弹不弹、第几步、完成记录、
 * 首页残留小字」。
 *
 * 不测 planner 的私有判断，也不依赖 Compose / Android 运行时；存储用内存键值，
 * 需要验证「重启不重复」时换一个新的会话、共用同一份存储。
 */
class FunctionGuideSessionTest {

    private fun newStore() = FunctionGuideStore(InMemoryGuideKeyValue())

    private fun facts(
        loggedIn: Boolean = true,
        seen: Boolean = false,
        pending: Boolean = false,
        completedSteps: Set<GuideStep> = emptySet(),
        locationUnmatched: Int? = 1,
        permGranted: Int = 0,
        dutyEnabled: Boolean = false,
    ) = GuideFacts(
        loggedIn = loggedIn,
        seen = seen,
        pending = pending,
        completedSteps = completedSteps,
        locationUnmatched = locationUnmatched,
        permGranted = permGranted,
        dutyEnabled = dutyEnabled,
    )

    /** 走完第 1 步，停在「教学楼位置」这一步。 */
    private fun atLocation(session: FunctionGuideSession): GuidePlan {
        session.onFacts(facts(pending = true))
        return session.onContinue()
    }

    /** 位置已全部匹配，走完介绍步，停在「权限检查」这一步。 */
    private fun atPermissions(
        session: FunctionGuideSession,
        permGranted: Int = 0,
        dutyEnabled: Boolean = false,
    ): GuidePlan {
        session.onFacts(
            facts(pending = true, locationUnmatched = 0, permGranted = permGranted, dutyEnabled = dutyEnabled),
        )
        return session.onContinue()
    }

    /** 位置与权限都已满足、值守还关着，走完介绍步，停在「自动值守」这一步。 */
    private fun atDuty(session: FunctionGuideSession): GuidePlan {
        session.onFacts(facts(pending = true, locationUnmatched = 0, permGranted = 3))
        return session.onContinue()
    }

    @Test
    fun 首次登录且有待播放标记时弹出第一步() {
        val session = FunctionGuideSession(newStore())
        val plan = session.onFacts(facts(pending = true))
        assertTrue(plan.visible)
        assertEquals(GuideStep.INTRO, plan.step)
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 未登录不弹也不写任何标记() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        val plan = session.onFacts(facts(loggedIn = false, pending = true))
        assertFalse(plan.visible)
        assertNull(plan.step)
        assertFalse(store.seen)
        assertFalse(store.pending)
    }

    @Test
    fun 老用户没有待播放标记时不动() {
        val store = newStore()
        val plan = FunctionGuideSession(store).onFacts(facts())
        assertFalse(plan.visible)
        assertFalse(store.seen)
        assertFalse(store.pending)
    }

    @Test
    fun 播放过之后冷启动不再自动弹() {
        val store = newStore()
        FunctionGuideSession(store).onFacts(facts(pending = true))

        // 进程被杀：新建会话，调用方可能还拿着旧的存储快照（pending 仍为 true）。
        val restarted = FunctionGuideSession(store).onFacts(facts(pending = true))
        assertFalse(restarted.visible)
        assertNull(restarted.step)
    }

    @Test
    fun 播放过且标记已落盘时也不弹() {
        val store = newStore()
        store.markSeen()
        val plan = FunctionGuideSession(store).onFacts(facts(seen = true))
        assertFalse(plan.visible)
    }

    @Test
    fun 继续第一步后进入教学楼位置步() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        val plan = atLocation(session)
        assertTrue(plan.visible)
        assertEquals(GuideStep.LOCATION, plan.step)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
        assertTrue(store.seen)
        assertFalse(store.pending)
    }

    @Test
    fun 跳过第一步也算完成并进入位置步() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(facts(pending = true))

        val plan = session.onSkip()
        assertTrue(plan.visible)
        assertEquals(GuideStep.LOCATION, plan.step)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 位置未匹配清零后自动结束并记完成() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atLocation(session)

        val plan = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertFalse(plan.visible)
        assertNull(plan.step)
        assertTrue(GuideStep.LOCATION in store.completedSteps)
        assertTrue(GuideStep.PERMISSIONS in store.completedSteps)
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 扫描未知不算完成也不自动前进() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atLocation(session)

        val plan = session.onFacts(facts(seen = true, locationUnmatched = null))
        assertTrue(plan.visible)
        assertEquals(GuideStep.LOCATION, plan.step)
        assertFalse(GuideStep.LOCATION in store.completedSteps)
    }

    @Test
    fun 仍有未匹配地点时不算完成() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atLocation(session)

        val plan = session.onFacts(facts(seen = true, locationUnmatched = 3))
        assertTrue(plan.visible)
        assertEquals(GuideStep.LOCATION, plan.step)
        assertFalse(GuideStep.LOCATION in store.completedSteps)
    }

    @Test
    fun 跳过位置步保持未完成并进入权限步() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atLocation(session)

        val plan = session.onSkip()
        assertTrue(plan.visible)
        assertEquals(GuideStep.PERMISSIONS, plan.step)
        assertFalse(GuideStep.LOCATION in store.completedSteps)
    }

    @Test
    fun 权限三项已满足时权限步直接记完成不播() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        val first = session.onFacts(
            facts(pending = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )

        // 三项在开场就已齐：权限步不该再被带一次，直接记完成。
        assertEquals(GuideStep.INTRO, first.step)
        assertTrue(GuideStep.PERMISSIONS in store.completedSteps)

        val plan = session.onContinue()
        assertFalse(plan.visible)
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 权限未满三项时继续不可用() {
        assertFalse(FunctionGuidePlanner.canContinue(GuideStep.PERMISSIONS, facts(permGranted = 2)))
        assertTrue(FunctionGuidePlanner.canContinue(GuideStep.PERMISSIONS, facts(permGranted = 3)))
    }

    @Test
    fun 权限没满时跳过保持未完成并留下单步小字() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        // 值守已开，只剩权限这一项：跳过后小字点名单步。
        atPermissions(session, dutyEnabled = true)

        val plan = session.onSkip()
        assertFalse(plan.visible)
        assertFalse(GuideStep.PERMISSIONS in store.completedSteps)
        assertEquals(GuideResidual.SingleStep(GuideStep.PERMISSIONS), plan.residual)
    }

    @Test
    fun 从系统设置回来两项变三项后自动前进() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        val atTwo = atPermissions(session, permGranted = 2)
        assertTrue(atTwo.visible)
        assertEquals(GuideStep.PERMISSIONS, atTwo.step)
        assertFalse(GuideStep.PERMISSIONS in store.completedSteps)

        // 用户去系统设置开了最后一项，回来 onResume 刷新成 3/3：不用再点继续。
        val plan = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertFalse(plan.visible)
        assertNull(plan.step)
        assertTrue(GuideStep.PERMISSIONS in store.completedSteps)
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 应用自启动不参与权限步的完成条件() {
        // GuideFacts 里没有「应用自启动」这一项：三项齐了就算满足，页面上的第四条
        // 引导行（只能手动放行）不会把权限步永远卡在未完成。
        val three = facts(locationUnmatched = 9, permGranted = 3)
        assertTrue(FunctionGuidePlanner.isSatisfied(GuideStep.PERMISSIONS, three))
        assertTrue(FunctionGuidePlanner.canContinue(GuideStep.PERMISSIONS, three))
        assertFalse(
            FunctionGuidePlanner.isSatisfied(
                GuideStep.PERMISSIONS,
                three.copy(permGranted = 2),
            ),
        )
    }

    @Test
    fun 跳过权限步后的残留小字补齐权限后消失() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atPermissions(session, dutyEnabled = true)

        val skipped = session.onSkip()
        assertFalse(skipped.visible)
        assertEquals(GuideResidual.SingleStep(GuideStep.PERMISSIONS), skipped.residual)

        val fixed = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertEquals(GuideResidual.None, fixed.residual)
    }

    @Test
    fun 开始时已满足的位置步直接记完成不再播() {
        val store = newStore()
        // 教学楼已经全部匹配：位置步在开场就被跳过，只播介绍步。
        val plan = FunctionGuideSession(store).onFacts(
            facts(pending = true, locationUnmatched = 0),
        )
        assertTrue(plan.visible)
        assertEquals(GuideStep.INTRO, plan.step)
        assertTrue(GuideStep.LOCATION in store.completedSteps)
    }

    @Test
    fun 完成全部可播放步骤后小字消失() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(
            facts(pending = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        val plan = session.onContinue()

        assertFalse(plan.visible)
        assertEquals(
            setOf(GuideStep.INTRO, GuideStep.LOCATION, GuideStep.PERMISSIONS, GuideStep.DUTY),
            store.completedSteps,
        )
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 中途退出留下多步小字() {
        val session = FunctionGuideSession(newStore())
        session.onFacts(facts(pending = true))

        val plan = session.onExit()
        assertFalse(plan.visible)
        assertEquals(GuideResidual.MultipleSteps(4), plan.residual)
    }

    @Test
    fun 点小字从第一个未完成步骤续上不回到已完成的介绍步() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atLocation(session)
        session.onExit()

        val resumed = session.resume()
        assertTrue(resumed.visible)
        assertEquals(GuideStep.LOCATION, resumed.step)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 退出只结束不补完成() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(facts(pending = true))

        val plan = session.onExit()
        assertFalse(plan.visible)
        assertEquals(emptySet<GuideStep>(), store.completedSteps)
        assertTrue(store.seen)
        assertFalse(store.pending)

        // 退出后同一次运行里再刷新事实，也不会自己续上。
        assertFalse(session.onFacts(facts(pending = true)).visible)
    }

    @Test
    fun 播放中重复刷新事实仍是同一步() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(facts(pending = true))

        val again = session.onFacts(facts(pending = true))
        assertTrue(again.visible)
        assertEquals(GuideStep.INTRO, again.step)
        assertEquals(emptySet<GuideStep>(), store.completedSteps)
    }

    @Test
    fun 退出登录不清完成记录且重新登录不重复弹() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(facts(pending = true))
        session.onContinue()

        val loggedOut = FunctionGuideSession(store).onFacts(facts(loggedIn = false, pending = true))
        assertFalse(loggedOut.visible)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)

        val loggedInAgain = FunctionGuideSession(store).onFacts(facts(pending = true))
        assertFalse(loggedInAgain.visible)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 被杀进程后残留的待播放标记会被清掉() {
        val store = newStore()
        store.markSeen()
        store.markPending()

        val plan = FunctionGuideSession(store).onFacts(facts(seen = true, pending = true))
        assertFalse(plan.visible)
        assertFalse(store.pending)
    }

    @Test
    fun 值守未开时继续不可用开了才可用() {
        assertFalse(FunctionGuidePlanner.canContinue(GuideStep.DUTY, facts(dutyEnabled = false)))
        assertTrue(FunctionGuidePlanner.canContinue(GuideStep.DUTY, facts(dutyEnabled = true)))
    }

    @Test
    fun 用户打开值守开关后自动前进并结束() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        val shown = atDuty(session)
        assertTrue(shown.visible)
        assertEquals(GuideStep.DUTY, shown.step)

        // 用户在「我的 → 自动值守」亲手打开总开关，落盘后事实变真：不用再点继续。
        val plan = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertFalse(plan.visible)
        assertNull(plan.step)
        assertTrue(GuideStep.DUTY in store.completedSteps)
        assertEquals(GuideResidual.None, plan.residual)
    }

    @Test
    fun 跳过值守步保持未完成并留下单步小字() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atDuty(session)

        val plan = session.onSkip()
        assertFalse(plan.visible)
        assertNull(plan.step)
        assertFalse(GuideStep.DUTY in store.completedSteps)
        assertEquals(GuideResidual.SingleStep(GuideStep.DUTY), plan.residual)
    }

    @Test
    fun 开场时值守已开则值守步直接记完成不弹() {
        val store = newStore()
        val first = FunctionGuideSession(store).onFacts(
            facts(pending = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertTrue(first.visible)
        assertEquals(GuideStep.INTRO, first.step)
        assertTrue(GuideStep.DUTY in store.completedSteps)
    }

    @Test
    fun 四项都完成时小字为无() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        session.onFacts(
            facts(pending = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        val plan = session.onContinue()
        assertFalse(plan.visible)
        assertEquals(GuideResidual.None, plan.residual)

        // 收起后再刷新事实，小字仍然不再出现。
        val again = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )
        assertEquals(GuideResidual.None, again.residual)
    }

    @Test
    fun 四项已完成时不弹但落盘已播放并清掉待播放() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        // 异常态：存储里四项都已完成，却还带着待播放标记、seen 仍为 false。
        // 这时不该再弹任何一步，但「已播放」与「清 pending」仍要落盘，避免下次复活。
        val plan = session.onFacts(
            facts(
                pending = true,
                completedSteps = setOf(
                    GuideStep.INTRO,
                    GuideStep.LOCATION,
                    GuideStep.PERMISSIONS,
                    GuideStep.DUTY,
                ),
            ),
        )

        assertFalse(plan.visible)
        assertNull(plan.step)
        assertEquals(GuideResidual.None, plan.residual)
        assertTrue(store.seen)
        assertFalse(store.pending)
    }

    @Test
    fun 值守未开时首页小字把值守步报出来() {
        val store = newStore()
        val session = FunctionGuideSession(store)
        atDuty(session)
        session.onExit()

        val plan = session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = false),
        )
        assertEquals(GuideResidual.SingleStep(GuideStep.DUTY), plan.residual)
    }

    // ------------------------------------------------------------ 重播（#306）

    @Test
    fun 重播从第一步开始且四步都不因完成或事实满足而跳过() {
        val store = newStore()
        store.markSeen()
        // 四步都完成、事实也都满足：普通播放会直接收起，重播仍要一步步走完。
        store.markCompleted(GuideStep.INTRO)
        store.markCompleted(GuideStep.LOCATION)
        store.markCompleted(GuideStep.PERMISSIONS)
        store.markCompleted(GuideStep.DUTY)
        val session = FunctionGuideSession(store)
        session.onFacts(
            facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true),
        )

        val intro = session.onReplay()
        assertTrue(intro.visible)
        assertEquals(GuideStep.INTRO, intro.step)

        assertEquals(GuideStep.LOCATION, session.onContinue().step)
        assertEquals(GuideStep.PERMISSIONS, session.onContinue().step)
        assertEquals(GuideStep.DUTY, session.onContinue().step)

        val end = session.onContinue()
        assertFalse(end.visible)
        assertNull(end.step)
        assertEquals(GuideResidual.None, end.residual)
        assertFalse(session.replaying)
    }

    @Test
    fun 重播中事实满足也不自动前进() {
        val store = newStore()
        store.markSeen()
        val session = FunctionGuideSession(store)
        val satisfied = facts(seen = true, locationUnmatched = 0, permGranted = 3, dutyEnabled = true)
        session.onFacts(satisfied)

        session.onReplay()
        assertEquals(GuideStep.LOCATION, session.onContinue().step)

        // 位置、权限、值守的事实都已满足，重播仍停在当前步，不替用户翻页。
        val again = session.onFacts(satisfied)
        assertTrue(again.visible)
        assertEquals(GuideStep.LOCATION, again.step)
        assertEquals(emptySet<GuideStep>(), store.completedSteps)
    }

    @Test
    fun 重播中的继续跳过与退出都不写存储() {
        val store = newStore()
        store.markSeen()
        store.markCompleted(GuideStep.INTRO)
        val session = FunctionGuideSession(store)
        session.onFacts(facts(seen = true))
        // 模拟一个残留的待播放标记：重播既不清它，也不写别的键。
        store.markPending()

        session.onReplay()
        session.onContinue()
        session.onSkip()
        session.onExit()

        assertTrue(store.seen)
        assertTrue(store.pending)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 重播结束后首页残留小字与重播前一致() {
        val store = newStore()
        store.markSeen()
        store.markCompleted(GuideStep.INTRO)
        val session = FunctionGuideSession(store)
        val snapshot = facts(seen = true, locationUnmatched = 2, permGranted = 0, dutyEnabled = false)
        val before = session.onFacts(snapshot).residual
        assertEquals(GuideResidual.MultipleSteps(3), before)

        session.onReplay()
        session.onContinue()
        session.onSkip()
        session.onExit()

        assertEquals(before, session.onFacts(snapshot).residual)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 重播中事实未满足时继续不可用跳过仍可用() {
        val unsatisfied = facts(seen = true, locationUnmatched = 1, permGranted = 2, dutyEnabled = false)
        assertTrue(FunctionGuidePlanner.canContinue(GuideStep.INTRO, unsatisfied))
        assertFalse(FunctionGuidePlanner.canContinue(GuideStep.LOCATION, unsatisfied))
        assertFalse(FunctionGuidePlanner.canContinue(GuideStep.PERMISSIONS, unsatisfied))
        assertFalse(FunctionGuidePlanner.canContinue(GuideStep.DUTY, unsatisfied))
    }

    @Test
    fun 重播后退出登录再登录仍不自动弹() {
        val store = newStore()
        store.markSeen()
        val session = FunctionGuideSession(store)
        session.onFacts(facts(seen = true))
        session.onReplay()
        session.onExit()

        // 退出登录：会话结束，已播放标记原样保留。
        assertFalse(
            FunctionGuideSession(store).onFacts(facts(loggedIn = false, seen = true)).visible,
        )

        // 重新登录时即使残留待播放标记，也不会再自动弹；标记被顺手清掉。
        val again = FunctionGuideSession(store).onFacts(facts(seen = true, pending = true))
        assertFalse(again.visible)
        assertFalse(store.pending)
    }

    @Test
    fun 老用户升级后没有待播放标记不会自动弹() {
        val store = newStore()
        // 老用户可能有历史完成记录，但登录时没有写待播放标记。
        store.markCompleted(GuideStep.INTRO)
        val plan = FunctionGuideSession(store).onFacts(facts(completedSteps = store.completedSteps))
        assertFalse(plan.visible)
        assertFalse(store.seen)
    }
}
