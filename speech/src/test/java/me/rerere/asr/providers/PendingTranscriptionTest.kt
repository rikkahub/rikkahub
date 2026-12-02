package me.rerere.asr.providers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingTranscriptionTest {
    private fun vadAutoCommitted(id: String) = PendingTranscription()
        .copy(serverVad = true, vadStoppedItems = setOf(id))
        .committed(id)

    @Test fun `earlier turn completing does not answer the final commit`() {
        val stopping = vadAutoCommitted("a").copy(awaitingCommit = true)
        val aDone = stopping.finished("a")
        assertFalse(aDone.isSettled)

        val bCommitted = aDone.committed("b")
        assertFalse(bCommitted.isSettled)
        assertTrue(bCommitted.finished("b").isSettled)
    }

    @Test fun `vad auto commit during stop does not answer the final commit`() {
        val stopping = PendingTranscription(serverVad = true, awaitingCommit = true)
        val autoCommitted = stopping.copy(vadStoppedItems = setOf("a")).committed("a")
        assertTrue(autoCommitted.awaitingCommit)
        assertFalse(autoCommitted.finished("a").isSettled)
    }

    @Test fun `without server vad a completed transcript answers the final commit`() {
        val stopping = PendingTranscription(awaitingCommit = true)
        assertTrue(stopping.finished("default").isSettled)
    }
}
