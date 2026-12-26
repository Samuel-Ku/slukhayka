package com.slukhayka.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondaryBookRouteFrameTest {
    @Test
    fun shelfCoversExistingRoutesButLetsNewChildDestinationsOpen() {
        assertTrue(shelfDetailOnTop("b", "b", "browser", "browser", true, true))
        assertTrue(shelfDetailOnTop("b", "b", null, null, true, true))
        assertFalse(shelfDetailOnTop("b", "b", null, "new-browser", false, false))
        assertFalse(shelfDetailOnTop("b", "b", null, null, false, true))
        assertFalse(shelfDetailOnTop("b", "other", null, null, false, false))
        assertFalse(shelfDetailOnTop(null, null, null, null, false, false))
    }


    @Test
    fun exitedParentCannotClaimAnUnrelatedBookDetail() {
        val staleRoute = SecondaryBookRouteFrame(
            parent = SecondaryBookParent.SERIES,
            originBookId = "book-a",
            detailBookId = "book-a",
            parentTitle = "Series A",
            parentUrl = "/series-a"
        )

        val afterUnrelatedBookOpened = staleRoute.withSelectedDetail(
            selectedBookId = "book-b",
            parentActive = false
        ).afterParentState(parentActive = false, childRouteOpen = false)

        assertEquals(SecondaryBookRouteFrame(), afterUnrelatedBookOpened)
        assertFalse(afterUnrelatedBookOpened.ownsDetail("book-b", parentActive = false))
    }

    @Test
    fun bookOpenedInsideTheOwnedParentReplacesTheCurrentDetailFrame() {
        val route = SecondaryBookRouteFrame(
            parent = SecondaryBookParent.PERSON,
            originBookId = "book-a",
            detailBookId = "book-a",
            parentName = "Авторка",
            parentPath = "/author"
        )

        val nestedBook = route.withSelectedDetail(
            selectedBookId = "book-b",
            parentActive = true
        )

        assertEquals("book-a", nestedBook.originBookId)
        assertEquals("book-b", nestedBook.detailBookId)
        assertTrue(nestedBook.ownsDetail("book-b", parentActive = true))
        assertFalse(nestedBook.ownsDetail("book-a", parentActive = true))
    }

    /**
     * #1208 / #1235 — the list-detail contract belongs to ALL four Explore book
     * lists, not only genre and series. A parent that is not one of them (or no
     * route at all) never keeps a pane.
     */
    @Test
    fun everyExploreBookListKeepsItsListBesideTheDetail() {
        listOf(
            SecondaryBookParent.SERIES,
            SecondaryBookParent.GENRE,
            SecondaryBookParent.TOP_100,
            SecondaryBookParent.PERSON
        ).forEach { parent ->
            assertTrue("$parent must keep the list", exploreParentKeepsListBesideDetail(parent))
        }
        assertFalse(exploreParentKeepsListBesideDetail(null))
    }
}
