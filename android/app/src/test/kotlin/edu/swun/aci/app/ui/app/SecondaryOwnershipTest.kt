package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.seat.FinderPanel
import org.junit.Assert.*
import org.junit.Test

class SecondaryOwnershipTest {
    private fun settle(nav: SecondaryNavigator) { nav.advance(10_000f) }

    @Test fun rootReplacementClearsHomeSecondaryEvenWhenDestinationIsMeAndPendingWins() {
        val nav = SecondaryNavigator()
        nav.reconcileRoot(MainTab.HOME, null)
        nav.open(SecondaryPage.Campus.EMPTY_ROOMS)
        settle(nav)
        nav.reconcileRoot(MainTab.ME, null)
        assertNull(nav.target)
        assertTrue(nav.scene.pages.isEmpty())
        nav.reconcileRoot(MainTab.HOME, null)
        nav.open(SecondaryPage.Campus.EMPTY_ROOMS)
        assertTrue(nav.reconcileRoot(MainTab.ME, MeSub.ABOUT))
        assertEquals(MeSub.ABOUT, nav.target?.sub)
        assertFalse(nav.reconcileRoot(MainTab.ME, null))
        assertEquals(MeSub.ABOUT, nav.target?.sub)
    }

    @Test fun explicitSameRootIntentClearsOldRouteAndOwnsItsNewDestination() {
        val nav = SecondaryNavigator()
        nav.reconcileRoot(MainTab.HOME, null)
        nav.open(SecondaryPage.Campus.EMPTY_ROOMS)
        settle(nav)
        val oldBack = checkNotNull(nav.beginBack())
        nav.progressBack(oldBack, .4f)
        nav.reconcileRoot(MainTab.HOME, null, forceReplace = true)
        assertNull(nav.target)
        assertFalse(nav.commitBack(oldBack))
        assertTrue(nav.scene.pages.isEmpty())

        nav.reconcileRoot(MainTab.ME, null)
        nav.open(MeSub.ACCOUNT)
        assertTrue(nav.reconcileRoot(MainTab.ME, MeSub.ABOUT, forceReplace = true))
        assertEquals(MeSub.ABOUT, nav.target?.sub)
    }

    @Test fun retiredPageActionsCannotNavigateForReplacementOrRepeatTheirCallback() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.ACCOUNT)
        val old = SecondaryRouteActions(nav, nav.activeLease)
        nav.open(MeSub.APPEARANCE)
        val current = SecondaryRouteActions(nav, nav.activeLease)
        var followups = 0
        old.back()
        old.push(MeSub.INSIGHT)
        old.closeAllThen { followups++ }
        old.backThen { followups++ }
        assertEquals(0, followups)
        assertEquals(MeSub.APPEARANCE, nav.target?.sub)
        current.backThen { followups++ }
        current.backThen { followups++ }
        assertEquals(1, followups)
        assertNull(nav.target)
    }

    @Test fun latePredictiveBackEventsAfterNotificationArrivesCannotMoveOrPopNewPage() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.ACCOUNT)
        settle(nav)
        val obsolete = checkNotNull(nav.beginBack())
        nav.progressBack(obsolete, .4f)
        assertTrue(nav.scene.gestureActive)
        nav.open(MeSub.SEAT_RECEIPTS)
        val replacement = nav.scene
        nav.progressBack(obsolete, .9f)
        assertFalse(nav.commitBack(obsolete))
        nav.cancelBack(obsolete)
        assertEquals(replacement, nav.scene)
        assertEquals(MeSub.SEAT_RECEIPTS, nav.target?.sub)
        assertEquals(FinderPanel.RECEIPT, nav.seatNavigationFor(checkNotNull(nav.target))?.panel)
    }

    @Test fun duplicateOrCancelledGestureCannotCancelANewerGestureOnTheSameVisit() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.ACCOUNT)
        settle(nav)
        val first = checkNotNull(nav.beginBack())
        nav.progressBack(first, .3f)
        val second = checkNotNull(nav.beginBack())
        nav.progressBack(second, .2f)
        val current = nav.scene
        nav.cancelBack(first)
        assertFalse(nav.commitBack(first))
        assertEquals(current, nav.scene)
        assertTrue(nav.commitBack(second))
        assertFalse(nav.commitBack(second))
        assertNull(nav.target)
    }

    @Test fun nestedMapBackClosesItsOwnLeafAndNeverPopsTheSeatVisit() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.SEAT)
        settle(nav)
        val frame = checkNotNull(nav.target)
        val seat = checkNotNull(nav.seatNavigationFor(frame))
        seat.openMap()
        val nested = checkNotNull(nav.beginBack())
        val still = nav.scene
        nav.progressBack(nested, .9f)
        assertEquals(still, nav.scene)
        assertTrue(nav.commitBack(nested))
        assertFalse(seat.mapExpanded)
        assertEquals(frame, nav.target)
        seat.openMap()
        val displaced = checkNotNull(nav.beginBack())
        seat.backFromMap() // another input already closed this destination
        assertFalse(nav.commitBack(displaced))
        assertEquals(frame, nav.target)
        val root = checkNotNull(nav.beginBack())
        assertTrue(nav.commitBack(root))
        assertNull(nav.target)
    }

    @Test fun recordsBackReconcilesThroughItsOwnerAndStaleMapGestureCannotCloseRecords() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.SEAT)
        settle(nav)
        val frame = checkNotNull(nav.target)
        val seat = checkNotNull(nav.seatNavigationFor(frame))
        var reconciliations = 0
        seat.onRecordsBack = { reconciliations++; seat.panel = null }
        seat.openMap()
        val old = checkNotNull(nav.beginBack())
        seat.backFromMap()
        seat.panel = edu.swun.aci.app.ui.seat.FinderPanel.RECEIPT
        assertFalse(nav.commitBack(old))
        assertEquals(0, reconciliations)
        assertEquals(frame, nav.target)
        val records = checkNotNull(nav.beginBack())
        nav.progressBack(records, .7f)
        assertTrue(nav.commitBack(records))
        assertEquals(1, reconciliations)
        assertFalse(nav.commitBack(records))
        assertEquals(frame, nav.target)
    }

    @Test fun reducedMotionDuringGestureDiscardsVisualTailAndCommitStillPopOnce() {
        val nav = SecondaryNavigator()
        nav.open(MeSub.ACCOUNT)
        settle(nav)
        val session = checkNotNull(nav.beginBack())
        nav.progressBack(session, .5f)
        nav.reducedMotion = true
        assertFalse(nav.scene.animating)
        val settled = nav.scene
        nav.reducedMotion = false
        nav.progressBack(session, .9f)
        assertEquals(settled, nav.scene)
        assertTrue(nav.commitBack(session))
        assertFalse(nav.commitBack(session))
        assertNull(nav.target)
    }

    @Test fun explicitReceiptNotificationReopensItsLeafEvenAtSameLogicalFrame() {
        val nav = SecondaryNavigator()
        nav.reconcileRoot(MainTab.ME, MeSub.SEAT_RECEIPTS)
        settle(nav)
        val frame = checkNotNull(nav.target)
        val prior = checkNotNull(nav.seatNavigationFor(frame))
        prior.panel = null
        prior.openMap()
        nav.reconcileRoot(MainTab.ME, MeSub.SEAT_RECEIPTS)
        val newer = checkNotNull(nav.seatNavigationFor(frame))
        assertNotSame(prior, newer)
        assertEquals(FinderPanel.RECEIPT, newer.panel)
        assertFalse(newer.mapExpanded)
    }

    @Test fun recreationRestoresCommittedStackWithoutGestureOrOldData() {
        val nav = SecondaryNavigator()
        nav.reconcileRoot(MainTab.SCHEDULE, null)
        nav.open(SecondaryPage.Campus.EMPTY_ROOMS)
        nav.push(MeSub.TCONFIG)
        settle(nav)
        val swipe = checkNotNull(nav.beginBack())
        nav.progressBack(swipe, .45f)
        assertTrue(nav.scene.gestureActive)

        val restored = SecondaryNavigator()
        assertTrue(restored.restoreRoute(nav.saveRoute()))
        assertEquals(SecondaryFrame(MeSub.TCONFIG, 2), restored.target)
        assertFalse(restored.scene.animating)
        assertFalse(restored.scene.gestureActive)
        assertFalse(restored.reconcileRoot(MainTab.SCHEDULE, null))
        restored.pop()
        val parent = checkNotNull(restored.target)
        assertEquals(SecondaryPage.Campus.EMPTY_ROOMS, parent.page)
        assertEquals("课表", restored.backLabelFor(parent))
        assertFalse(restored.reconcileRoot(MainTab.ME, null))
        assertNull(restored.target)
    }

    @Test fun restoredSeatRouteKeepsHomeEntranceButNotPrivateWorkspaceState() {
        val nav = SecondaryNavigator()
        nav.reconcileRoot(MainTab.HOME, null)
        nav.openSeat(fromHome = true, showReservations = true)
        settle(nav)
        val original = checkNotNull(nav.seatNavigationFor(checkNotNull(nav.target)))
        original.panel = null
        original.openMap()

        val restored = SecondaryNavigator()
        assertTrue(restored.restoreRoute(nav.saveRoute()))
        val frame = checkNotNull(restored.target)
        val seat = checkNotNull(restored.seatNavigationFor(frame))
        assertEquals("首页", restored.backLabelFor(frame))
        assertEquals(FinderPanel.RECEIPT, seat.panel)
        assertFalse(seat.mapExpanded)
        assertFalse(restored.scene.animating)
        assertNotSame(original, seat)
    }

    @Test fun unknownSavedRoutesFailClosedAndFreshRootIsHome() {
        val nav = SecondaryNavigator()
        assertFalse(nav.restoreRoute(listOf("SCHEDULE", "me:UNKNOWN:home")))
        assertNull(nav.target)
        assertEquals(MainTab.HOME, restoreSavedMainTab(null))
        assertEquals(MainTab.HOME, restoreSavedMainTab("unknown"))
        assertEquals(MainTab.SCHEDULE, restoreSavedMainTab(MainTab.SCHEDULE.name))
    }
}
