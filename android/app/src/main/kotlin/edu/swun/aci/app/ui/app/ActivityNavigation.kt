package edu.swun.aci.app.ui.app

import android.os.Bundle
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.app.ui.DutyDeepLinkTarget
import edu.swun.aci.app.ui.NotifyScreen
import edu.swun.aci.app.ui.deepLinkTargetFromIntent
import edu.swun.aci.app.ui.seat.SeatRoutes

/**
 * The only persisted navigation data is a root/secondary destination and schedule term/week.
 * No credentials, popup content, school response, or gesture phase is saved.
 */
internal data class RootNavigationSnapshot(
    val tab: MainTab = MainTab.HOME,
    val pending: MeSub? = null,
    val viewWeek: Int? = null,
    val previewTermId: String? = null,
    val previewWeek: Int = 1,
) {
    fun write(bundle: Bundle) {
        bundle.putString(ROOT_TAB, tab.name)
        bundle.putString(PENDING_SUB, pending?.name)
        bundle.putInt(VIEW_WEEK, viewWeek ?: 0)
        bundle.putString(PREVIEW_TERM, previewTermId)
        bundle.putInt(PREVIEW_WEEK, previewWeek)
    }

    companion object {
        private const val ROOT_TAB = "navigation.rootTab"
        private const val PENDING_SUB = "navigation.pendingSub"
        private const val VIEW_WEEK = "navigation.viewWeek"
        private const val PREVIEW_TERM = "navigation.previewTerm"
        private const val PREVIEW_WEEK = "navigation.previewWeek"

        fun read(bundle: Bundle?): RootNavigationSnapshot = decode(
            bundle?.getString(ROOT_TAB),
            bundle?.getString(PENDING_SUB),
            bundle?.getInt(VIEW_WEEK, 0) ?: 0,
            bundle?.getString(PREVIEW_TERM),
            bundle?.getInt(PREVIEW_WEEK, 1) ?: 1,
        )
        fun decode(
            tabName: String?,
            pendingName: String?,
            viewWeek: Int,
            previewTermId: String?,
            previewWeek: Int,
        ): RootNavigationSnapshot = RootNavigationSnapshot(
            tab = restoreSavedMainTab(tabName),
            pending = MeSub.entries.firstOrNull { it.name == pendingName },
            viewWeek = viewWeek.takeIf { it > 0 },
            previewTermId = previewTermId?.trim()?.takeIf { it.isNotEmpty() },
            previewWeek = previewWeek.coerceAtLeast(1),
        )
    }
}

/**
 * A plain launcher/onNewIntent has no new destination. On recreation the saved root owns
 * navigation; a fresh notification/widget may explicitly replace it. Unknown explicit
 * notification kinds still use the parser's historical Home fallback.
 */
internal fun resolveRootDeepLink(
    kind: String?,
    arg: String?,
    fromWidget: Boolean,
    openedLateClockIn: Boolean,
): DutyDeepLinkTarget? = if (kind != null || fromWidget || openedLateClockIn) {
    deepLinkTargetFromIntent(kind, arg)
} else {
    null
}

internal data class RootDeepLinkPresentation(
    val tab: MainTab,
    val overlay: Overlay,
    val pending: MeSub?,
    val status: String,
)

internal fun rootPresentationFor(target: DutyDeepLinkTarget): RootDeepLinkPresentation = when (target.screen) {
    NotifyScreen.LOGIN -> RootDeepLinkPresentation(MainTab.ME, Overlay.LOGIN, null, "来自通知：请到登录页核对账号。")
    NotifyScreen.PERMISSIONS -> RootDeepLinkPresentation(MainTab.ME, Overlay.NONE, MeSub.PERMS, "来自通知：请检查权限。")
    NotifyScreen.SETTINGS -> RootDeepLinkPresentation(
        MainTab.ME, Overlay.NONE, SeatRoutes.fromNotification(target.section) ?: MeSub.GUARD,
        SeatRoutes.description(target.section) ?: "来自通知：请检查自动值守。",
    )
    NotifyScreen.ROOMS -> RootDeepLinkPresentation(
        MainTab.ME, Overlay.NONE, MeSub.ROOMS,
        ServiceRuntimeLogic.roomPickerPrompt(target.roomName ?: "未知教室"),
    )
    NotifyScreen.TODAY -> RootDeepLinkPresentation(MainTab.HOME, Overlay.NONE, null, "来自通知：今日值守状态已刷新。")
    NotifyScreen.SIGN_FAILURES -> RootDeepLinkPresentation(MainTab.HOME, Overlay.NONE, null, "来自通知：签到失败列表。")
}
