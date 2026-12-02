package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BootInputRevisionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun disabledDoesNotCreateFiles() {
        val directory = File(tmp.root, "inputs")
        val store = BootInputRevision(directory)
        assertEquals(42, store.change { 42 })
        assertFalse(directory.exists())
    }

    @Test fun editsInvalidatePreviouslyCapturedGeneration() {
        val store = BootInputRevision(File(tmp.root, "inputs"))
        val old = requireNotNull(store.capture())
        assertTrue(store.matches(old))
        store.change { assertFalse(store.matches(old)) }
        val fresh = requireNotNull(store.capture())
        assertNotEquals(old, fresh)
        assertTrue(store.matches(fresh))
        assertFalse(store.matches(old))
    }

    @Test fun unchangedValueKeepsGenerationButFencesCaptureDuringWrite() {
        val directory = File(tmp.root, "inputs")
        val store = BootInputRevision(directory)
        val old = requireNotNull(store.capture())
        store.changeIf({ false }) {
            assertNull(BootInputRevision(directory).capture())
        }
        assertTrue(store.matches(old))
    }

    @Test fun concurrentAndNestedChangesBlockCapture() {
        val directory = File(tmp.root, "inputs")
        val writer = BootInputRevision(directory)
        val reader = BootInputRevision(directory)
        val old = requireNotNull(writer.capture())
        writer.change {
            assertNull(reader.capture())
            reader.change {
                assertNull(writer.capture())
            }
            assertNull(reader.capture())
        }
        assertFalse(reader.matches(old))
        assertTrue(reader.matches(reader.capture()))
    }

    @Test fun abandonedLeaseIsRecoveredOnlyByInteractiveCapture() {
        val directory = File(tmp.root, "inputs")
        val store = BootInputRevision(directory)
        val old = requireNotNull(store.capture())
        val orphan = File(directory, "pending-abandoned")
        orphan.writeText("")
        assertFalse(store.matches(old))
        assertEquals(old, store.capture())
        assertFalse(orphan.exists())
    }

    @Test fun failedMutationDoesNotRearmOldSnapshot() {
        val store = BootInputRevision(File(tmp.root, "inputs"))
        val old = requireNotNull(store.capture())
        assertTrue(runCatching { store.change { error("failed") } }.isFailure)
        assertFalse(store.matches(old))
        assertTrue(store.matches(store.capture()))
    }

    @Test fun outerTransactionLeasePreventsCaptureAfterIndividualDaoWrites() {
        val directory = File(tmp.root, "inputs")
        val store = BootInputRevision(directory)
        val observer = BootInputRevision(directory)
        val initial = requireNotNull(store.capture())

        // A no-op subscription refresh writes only its metadata.
        store.changeIf({ false }) {
            store.changeIf({ false }) { assertNull(observer.capture()) }
            assertNull(observer.capture())
        }
        assertTrue(observer.matches(initial))

        // The outer transaction is not yet committed when its DAO lease ends.
        store.changeIf({ false }) {
            store.change { assertNull(observer.capture()) }
            assertNull(observer.capture())
            assertFalse(observer.matches(initial))
        }
        val committed = requireNotNull(observer.capture())
        assertNotEquals(initial, committed)
        assertTrue(store.matches(committed))
    }

    @Test fun failedOuterTransactionReleasesFenceWithoutRestoringStaleRevision() {
        val directory = File(tmp.root, "inputs")
        val store = BootInputRevision(directory)
        val old = requireNotNull(store.capture())
        assertTrue(runCatching {
            store.changeIf({ false }) {
                store.change { }
                error("transaction rolled back")
            }
        }.isFailure)
        assertFalse(store.matches(old))
        assertTrue(store.matches(store.capture()))
    }
}
