package edu.swun.aci.app.ui.app.guide

/**
 * 功能引导的唯一 UI 接缝：页面与弹窗只跟它打交道。
 *
 * 会话自己持有当前步骤、调用纯逻辑 [FunctionGuidePlanner] 与 [FunctionGuideStore]；
 * 调用方传入一组 [GuideFacts]，拿到一个 [GuidePlan]，然后只做两件事——显示当前
 * 步骤，或按动作推进。不碰 planner 的判断，也不碰存储的键名与字符串格式。
 *
 * 播放语义（#302 / #303）：
 * - 第一次看到「已登录 + 有 pending + 从未播放」时，**先记已播放、清 pending**，
 *   再开始播放；**决定显示即算播放过**（不是等聚光灯真正画出来），进程在下一帧
 *   被杀也不会重复自动播放。若显示随后被打断，首页残留小字仍会把没做完的步骤
 *   领回来。
 * - 开始时先按事实把已经满足的可播放步骤标为完成，从第一个未完成的步骤开始：
 *   教学楼已经全部匹配的学生不会再被带去绑一次。
 * - 播放中事实满足当前步（例如未匹配地点清零）会自动前进，不需要再点一次继续。
 * - 「继续」「跳过这步」对 [GuideStep.INTRO] 都算完成；其余步骤跳过后保持未完成，
 *   由首页残留小字把它们领回来。
 * - 「退出」只结束，不补完成；退出登录不清理完成记录，重新登录时 `seen` 已经为真，
 *   不重复弹。
 *
 * 重播（#306）：
 * - [onReplay] 从第一步开始，按 [GuideCatalog.playableSteps] 顺序逐步展示四步，
 *   不因「已完成」或「事实已满足」跳过。
 * - 重播只读不写：不动 `seen` / `pending` / 完成记录，也不接受事实驱动的自动前进；
 *   推进只由继续 / 跳过 / 退出驱动。结束后首页残留小字与重播前一致。
 */
class FunctionGuideSession(private val store: FunctionGuideStore) {

    private var current: GuideStep? = null
    private var facts: GuideFacts = GuideFacts(loggedIn = false, seen = false, pending = false)

    /** 是否处于重播模式；重播期间所有自动推进与存储写入都关闭。 */
    var replaying: Boolean = false
        private set

    /**
     * 用最新的外部事实刷新计划。
     *
     * 可以重复调用：播放中返回同一步；当前步的事实满足时自动前进；播放结束后
     * 即使调用方还拿着旧的存储快照（`pending == true`、`seen == false`），会话也会
     * 再查一次 [FunctionGuideStore.seen]，不会因为一次重组把引导重新弹出来。
     */
    fun onFacts(facts: GuideFacts): GuidePlan {
        this.facts = facts
        if (!facts.loggedIn) {
            // 中途退出登录等同结束：不再自动续上，完成记录原样保留。
            current = null
            replaying = false
            return planNow()
        }
        if (replaying) {
            // 重播期间不自动前进：已满足的步骤也要由用户自己点继续 / 跳过。
            return planNow()
        }
        val step = current
        if (step != null) {
            // 回到页面 / 扫描结果变化：当前步已经由外部事实满足时自动前进。
            if (FunctionGuidePlanner.isSatisfied(step, facts)) {
                store.markCompleted(step)
                current = advanceAfter(step)
            }
            return planNow()
        }

        if (FunctionGuidePlanner.shouldStart(facts) && !store.seen) {
            // 显示即算播放过：先落盘再返回计划，进程在下一帧被杀也不会重播。
            store.markSeen()
            store.clearPending()
            current = advanceAfter(null)
            return planNow()
        }
        if (facts.pending && store.seen) {
            // 上次写完 seen 还没来得及清 pending 就被杀进程：这里顺手收口，别让它以后复活。
            store.clearPending()
        }
        return planNow()
    }

    /** 「继续」：当前步骤算完成，然后走到下一个还需要补的步骤。 */
    fun onContinue(): GuidePlan {
        val step = current ?: return planNow()
        if (replaying) {
            // 重播：只往下走一步，不记完成、不看事实是否满足。
            advanceReplay(step)
            return planNow()
        }
        store.markCompleted(step)
        current = advanceAfter(step)
        return planNow()
    }

    /** 「跳过这步」：INTRO 算完成，其余步骤保持未完成，但仍然往下走。 */
    fun onSkip(): GuidePlan {
        val step = current ?: return planNow()
        if (replaying) {
            // 重播：跳过只是翻到下一步，不补完成。
            advanceReplay(step)
            return planNow()
        }
        if (FunctionGuidePlanner.skipCompletes(step)) store.markCompleted(step)
        current = advanceAfter(step)
        return planNow()
    }

    /** 「退出」：只结束这一次播放，不补完成；未完成的步骤留给首页小字。 */
    fun onExit(): GuidePlan {
        current = null
        replaying = false
        return planNow()
    }

    /**
     * 「我的 → 关于 → 重新看功能引导」：从第一步开始重播四步。
     *
     * 重播只读不写，也不受完成条件自动跳过：四步都会依次展示，用户自己决定继续、
     * 跳过还是退出。注意「继续」仍与首次播放同条件——它要求当前步的事实已经满足；
     * 只想翻页、不想改变状态时点「跳过这步」，不要点灰着的「继续」。未登录时不
     * 启动（关于页本身只对已登录用户可达）。
     */
    fun onReplay(): GuidePlan {
        if (!facts.loggedIn) return planNow()
        replaying = true
        current = GuideCatalog.playableSteps.firstOrNull()
        return planNow()
    }

    /**
     * 从首页残留小字续上：从**第一个未完成**的可播放步骤开始，不从头重播。
     *
     * 已经完成的步骤不会被再次带回；没有剩余步骤时只收起小字。
     */
    fun resume(): GuidePlan {
        if (!facts.loggedIn) return planNow()
        // 重播正开着时，首页小字不该把它替换成「从第一个未完成步骤续上」。
        if (replaying) return planNow()
        if (current == null) current = advanceAfter(null)
        return planNow()
    }

    /** 重播里只按固定顺序翻页：不看完成记录，也不管事实是否已经满足。 */
    private fun advanceReplay(from: GuideStep) {
        val steps = GuideCatalog.playableSteps
        current = steps.drop(steps.indexOf(from) + 1).firstOrNull()
        if (current == null) replaying = false
    }

    /**
     * 从 [from] 之后继续；[from] 为 null 表示从列表开头找。
     *
     * 先把「事实已经满足」的可播放步骤记完成，再取下一个还没完成、也没被事实满足的
     * 步骤。教学楼已经全部匹配时，LOCATION 会在这一步被跳过而不是再播一次。
     */
    private fun advanceAfter(from: GuideStep?): GuideStep? {
        adoptSatisfied()
        return FunctionGuidePlanner.nextStep(from, facts, completedNow())
    }

    private fun adoptSatisfied() {
        GuideCatalog.playableSteps
            .filter { FunctionGuidePlanner.isSatisfied(it, facts) && it !in completedNow() }
            .forEach(store::markCompleted)
    }

    /** 存储是权威，调用方拿来的快照只是补充：动作刚写完的完成项立刻参与判断。 */
    private fun completedNow(): Set<GuideStep> =
        facts.completedSteps + store.completedSteps

    /** 补上会话刚写进存储、但调用方快照还没跟上的两件事：已播放、已完成步骤。 */
    private fun planNow(): GuidePlan {
        val effective = facts.copy(
            seen = facts.seen || store.seen,
            completedSteps = completedNow(),
        )
        return FunctionGuidePlanner.plan(effective, current, effective.completedSteps)
    }
}
