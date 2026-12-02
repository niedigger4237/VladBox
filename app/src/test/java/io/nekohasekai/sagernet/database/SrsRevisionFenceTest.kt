package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SrsRevisionFenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun deleteAndRecreateCannotReviveOldTicket() {
        val dir = folder.newFolder()
        val name = "geosite-ru.srs"
        val first = SrsRevisionFence(dir) {}
        val pending = first.ticket(name)
        first.changed(name)
        val second = SrsRevisionFence(dir) {}
        assertFalse(second.isCurrent(pending))
        val afterDelete = second.ticket(name)
        second.changed(name)
        assertFalse(first.isCurrent(afterDelete))
        assertFalse(first.isCurrent(pending))
        assertTrue(first.isCurrent(second.ticket(name)))
    }

    @Test fun unrelatedChangesPreserveBatchTicketsButRestoreInvalidatesAll() {
        val dir = folder.newFolder()
        val fence = SrsRevisionFence(dir) {}
        val a = fence.ticket("geoip-ru.srs")
        val b = fence.ticket("geosite-ru.srs")
        fence.changed(a.name)
        assertFalse(fence.isCurrent(a))
        assertTrue(fence.isCurrent(b))
        fence.replacedAll()
        assertFalse(fence.isCurrent(b))
        assertTrue(fence.isCurrent(fence.ticket(b.name)))
    }

    @Test fun extensionCaseVariantsShareRevision() {
        val fence = SrsRevisionFence(folder.newFolder()) {}
        val old = fence.ticket("custom.SRS")
        fence.changed("custom.srs")
        assertFalse(fence.isCurrent(old))
    }
    @Test fun cacheEpochChangesEvenWhenAssetReturnsToPriorContents() {
        val dir = folder.newFolder()
        val fence = SrsRevisionFence(dir) {}
        val original = fence.cacheEpoch()
        val unrelated = fence.ticket("geosite-other.srs")
        fence.changed("geosite-ru.srs")
        val second = fence.cacheEpoch()
        assertNotEquals(original, second)
        fence.changed("geosite-ru.srs")
        assertNotEquals(original, fence.cacheEpoch())
        assertNotEquals(second, fence.cacheEpoch())
        assertTrue(fence.isCurrent(unrelated))
        assertEquals(fence.cacheEpoch(), SrsRevisionFence(dir) {}.cacheEpoch())
        val third = fence.cacheEpoch()
        fence.replacedAll()
        assertNotEquals(third, fence.cacheEpoch())
    }

    @Test fun sourceAssignmentInvalidatesPendingTransferButNotDnsCache() {
        val dir = folder.newFolder()
        val fence = SrsRevisionFence(dir) {}
        val before = fence.cacheEpoch()
        val ticket = fence.ticket("geosite-ru.srs")
        val other = fence.ticket("geoip-ru.srs")
        fence.sourceChanged(ticket.name)
        assertFalse(fence.isCurrent(ticket))
        assertTrue(fence.isCurrent(other))
        assertEquals(before, fence.cacheEpoch())
        assertEquals(before, SrsRevisionFence(dir) {}.cacheEpoch())
    }

    @Test fun committedDeleteRemovesMarkerWithoutRevivingMissingFileAdmission() {
        val dir = folder.newFolder()
        val fence = SrsRevisionFence(dir) {}
        val name = "geosite-ru.srs"
        val marker = java.io.File(dir, ".srs-rev-geosite-ru")
        val pending = fence.ticket(name)
        val unrelated = fence.ticket("geoip-other.srs")
        assertNotNull(pending.revision)
        assertTrue(marker.isFile)
        fence.changed(name)
        val installed = fence.ticket(name)
        fence.changed(name)
        fence.removeDeleted(name)
        assertFalse(marker.exists())
        assertFalse(fence.isCurrent(pending))
        assertFalse(fence.isCurrent(installed))
        assertFalse(fence.isCurrent(SrsRevisionFence.Ticket(name, pending.epoch, null)))
        assertFalse(marker.exists()) // Validation must be read-only.
        assertTrue(fence.isCurrent(unrelated))
        val fresh = SrsRevisionFence(dir) {}.ticket(name)
        assertNotEquals(pending.revision, fresh.revision)
        assertFalse(fence.isCurrent(pending))
        assertTrue(fence.isCurrent(fresh))
    }

    @Test fun startupPruneOnlyRemovesUnmatchedRevisionMarkers() {
        val dir = folder.newFolder()
        val fence = SrsRevisionFence(dir) {}
        val live = fence.ticket("geoip-ru.SRS")
        java.io.File(dir, "geoip-ru.SRS").writeText("test")
        val orphan = fence.ticket("geosite-deleted.srs")
        val samePrefix = fence.ticket("geoip-ru-extra.srs")
        java.io.File(dir, ".srs-mutation.lock").writeText("")
        java.io.File(dir, ".srs-revision-123.tmp").writeText("temporary")
        fence.changed("geoip-ru.SRS")
        val current = fence.ticket(live.name)
        val epoch = fence.cacheEpoch()
        fence.pruneOrphans()
        assertTrue(java.io.File(dir, ".srs-rev-geoip-ru").isFile)
        assertFalse(java.io.File(dir, ".srs-rev-geosite-deleted").exists())
        assertFalse(java.io.File(dir, ".srs-rev-geoip-ru-extra").exists())
        assertTrue(java.io.File(dir, ".srs-mutation.lock").exists())
        assertTrue(java.io.File(dir, ".srs-revision-123.tmp").exists())
        assertFalse(fence.isCurrent(orphan))
        assertFalse(fence.isCurrent(samePrefix))
        assertTrue(fence.isCurrent(current))
        assertEquals(epoch, fence.cacheEpoch())
        fence.pruneOrphans() // Idempotent.
        assertTrue(fence.isCurrent(current))
    }
}
