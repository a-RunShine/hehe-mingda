package edu.swun.aci.app.widget

import android.content.Context
import java.time.LocalDateTime

/** 渲染器要用的入口：读本机事实，再交给 [WidgetSnapshotPlanner]。 */
object SnapshotBuilder {

    fun focusIndex(snap: WidgetSnapshot): Int = WidgetSnapshotPlanner.focusIndex(snap)

    fun build(
        context: Context,
        surface: WidgetSurface,
        now: LocalDateTime = LocalDateTime.now(),
    ): WidgetSnapshot {
        val facts = WidgetFactsLoader.load(context, now)
        return WidgetSnapshotPlanner.build(
            surface = surface,
            authenticated = facts.authenticated,
            scheduleSynced = facts.scheduleSynced,
            dutyEnabled = facts.dutyEnabled,
            lessons = facts.lessons,
            signedAtByCourse = facts.signedAtByCourse,
            nowMinutes = facts.nowMinutes,
        )
    }
}
