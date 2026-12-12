package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class UserCheckpointTest {
    private fun key(i: Long) = UUID(4, i)
    private fun row(id: Long, target: Long) = UserAutoSelectRow(id, key(id).toString(), 10, 4,
        UserAutoSelect(UserPolicy(UserStrategy.roundRobin, includeNew = true),
            listOf(UserMember(key(target), "0".repeat(64), UserChoice.EXCLUDED))).encode(), 111, 222)

    @Test fun typedRestorePreservesOwnerAndRequiresExplicitSourceMapping() {
        val original = row(1, 2)
        val restored = UserAutoSelectStore.validateCheckpoint(listOf(original), mapOf(10L to 99L)).single()
        assertEquals(original.copy(sourceId = 99, definition = restored.definition), restored)
        assertNotSame(original.definition, restored.definition)
        assertArrayEquals(original.definition, restored.definition)
        val model = UserAutoSelect.decode(restored.definition)
        assertEquals(UserChoice.EXCLUDED, model.members.single().choice)
        assertTrue(model.policy.includeNew)
        assertNull(UserAutoSelectStore.validateCheckpoint(listOf(original), emptyMap()).single().sourceId)
    }

    @Test fun cyclicLogicalReferencesDuplicateOwnersAndMalformedRowsFailTogether() {
        for (batch in listOf(listOf(row(1, 1)), listOf(row(1, 2), row(2, 1)),
            listOf(row(1, 3), row(2, 4).copy(uuid = key(1).toString())),
            listOf(row(1, 3), row(2, 4).copy(definition = byteArrayOf(0))))) {
            assertThrows(IllegalArgumentException::class.java) {
                UserAutoSelectStore.validateCheckpoint(batch, mapOf(10L to 10L))
            }
        }
    }
}
