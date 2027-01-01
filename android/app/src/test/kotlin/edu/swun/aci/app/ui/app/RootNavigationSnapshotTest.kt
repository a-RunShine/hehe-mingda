package edu.swun.aci.app.ui.app

import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.ui.NotifyScreen
import org.junit.Assert.*
import org.junit.Test

class RootNavigationSnapshotTest {
    @Test fun decodedRouteKeepsScheduleAndWeekButRejectsUnknownNames() {
        val saved = RootNavigationSnapshot.decode("SCHEDULE", "ROOMS", 7, "2026-2027-2", 3)
        assertEquals(MainTab.SCHEDULE, saved.tab)
        assertEquals(MeSub.ROOMS, saved.pending)
        assertEquals(7, saved.viewWeek)
        assertEquals("2026-2027-2", saved.previewTermId)
        assertEquals(3, saved.previewWeek)
        assertEquals(RootNavigationSnapshot(), RootNavigationSnapshot.decode("UNKNOWN", "gone", 0, "  ", -1))
    }

    @Test fun normalLauncherHasNoNewDestinationButWidgetsAndNotificationsDo() {
        assertNull(resolveRootDeepLink(null, null, false, false))
        assertNull(resolveRootDeepLink(null, "stray", false, false))
        val widget = checkNotNull(resolveRootDeepLink(null, null, true, false))
        assertEquals(MainTab.HOME, rootPresentationFor(widget).tab)
        val late = checkNotNull(resolveRootDeepLink(null, null, false, true))
        assertEquals(MainTab.HOME, rootPresentationFor(late).tab)
        val permissions = checkNotNull(resolveRootDeepLink(NotificationDeepLinks.KIND_SETTINGS, "permissions", false, false))
        assertEquals(MeSub.PERMS, rootPresentationFor(permissions).pending)
        assertEquals(MainTab.ME, rootPresentationFor(permissions).tab)
        val account = checkNotNull(resolveRootDeepLink(NotificationDeepLinks.KIND_SETTINGS, "account", false, false))
        assertEquals(Overlay.LOGIN, rootPresentationFor(account).overlay)
        val room = checkNotNull(resolveRootDeepLink(NotificationDeepLinks.KIND_REGION_PICKER, "假想教室", false, false))
        assertEquals("假想教室", room.roomName)
        assertEquals(MeSub.ROOMS, rootPresentationFor(room).pending)
        val failures = checkNotNull(resolveRootDeepLink(NotificationDeepLinks.KIND_SIGN_FAILURES, null, false, false))
        assertEquals(NotifyScreen.SIGN_FAILURES, failures.screen)
        assertTrue(failures.openSignFailures)
        assertEquals(MainTab.HOME, rootPresentationFor(failures).tab)
        assertNull(rootPresentationFor(failures).pending)
        val unknown = checkNotNull(resolveRootDeepLink("future_kind", null, false, false))
        assertEquals(MainTab.HOME, rootPresentationFor(unknown).tab)
    }
}
