package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.collections.CuratorIdentity
import com.slukhayka.audiobooks.ui.screens.isOwnPublicCollection
import com.slukhayka.audiobooks.ui.screens.publicCollectionAuthorActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #1821 — the Listen collection page owns exactly when the curator id matches.
 *
 * The page is fed by [publicCollectionAuthorActions], so these cases are the
 * actions the sheet is offered: an author never reports or rates themselves and
 * keeps only the delete of a hidden collection; everyone else never deletes.
 */
class HomeScreenOwnershipTest {

    @Test
    fun `the curator author id is own`() {
        val uid = "listener-1"
        assertTrue(isOwnPublicCollection(CuratorIdentity.authorId(uid), uid))
    }

    @Test
    fun `another listener is not own`() {
        assertFalse(isOwnPublicCollection(CuratorIdentity.authorId("listener-2"), "listener-1"))
    }

    @Test
    fun `no profile or a blank id is never own`() {
        assertFalse(isOwnPublicCollection("", null))
        assertFalse(isOwnPublicCollection("", " "))
    }

    @Test
    fun `the author is offered no report`() {
        val uid = "listener-1"
        val actions = publicCollectionAuthorActions(CuratorIdentity.authorId(uid), uid)

        assertTrue(actions.isOwn)
        assertFalse("an author never reports themselves", actions.canReport)
    }

    @Test
    fun `the author keeps the delete of a hidden collection`() {
        val uid = "listener-1"
        val actions = publicCollectionAuthorActions(CuratorIdentity.authorId(uid), uid)

        assertTrue(actions.isOwn)
        assertTrue("a hidden own collection keeps its only action", actions.canDelete)
    }

    @Test
    fun `another listener keeps the report and is never offered the delete`() {
        val actions =
            publicCollectionAuthorActions(CuratorIdentity.authorId("listener-2"), "listener-1")

        assertFalse(actions.isOwn)
        assertTrue(actions.canReport)
        assertFalse(actions.canDelete)
    }

    @Test
    fun `no signed-in identity is a reader with the report and no delete`() {
        val authorId = CuratorIdentity.authorId("listener-1")

        assertEquals(
            publicCollectionAuthorActions(authorId, null),
            publicCollectionAuthorActions(authorId, " ")
        )
        assertFalse(publicCollectionAuthorActions(authorId, null).isOwn)
        assertTrue(publicCollectionAuthorActions(authorId, null).canReport)
        assertFalse(publicCollectionAuthorActions(authorId, null).canDelete)
    }

    @Test
    fun `a blank author id is never own`() {
        val actions = publicCollectionAuthorActions("", "listener-1")

        assertFalse(actions.isOwn)
        assertTrue(actions.canReport)
        assertFalse(actions.canDelete)
    }
}
