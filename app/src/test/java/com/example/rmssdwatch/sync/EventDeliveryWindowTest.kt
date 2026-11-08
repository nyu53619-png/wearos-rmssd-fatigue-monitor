package com.example.rmssdwatch.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventDeliveryWindowTest {
    @Test
    fun acknowledgementsDrainBacklogWithoutExceedingCapacity() {
        val window = EventDeliveryWindow(capacity = 2, retryAfterMillis = 30_000)
        val pending = mutableListOf("a", "b", "c", "d", "e")
        assertEquals(listOf("a", "b"), window.next(pending, 1_000))
        assertTrue(window.next(pending, 1_001).isEmpty())

        pending.remove("a")
        window.acknowledged("a")
        assertEquals(listOf("c"), window.next(pending, 1_002))
        pending.remove("b")
        window.acknowledged("b")
        assertEquals(listOf("d"), window.next(pending, 1_003))
        pending.remove("c")
        window.acknowledged("c")
        assertEquals(listOf("e"), window.next(pending, 1_004))
    }

    @Test
    fun unacknowledgedEventsRotateAfterExpiry() {
        val window = EventDeliveryWindow(capacity = 1, retryAfterMillis = 30_000)
        assertEquals(listOf("a"), window.next(listOf("a", "b"), 100))
        assertTrue(window.next(listOf("a", "b"), 30_099).isEmpty())
        assertEquals(listOf("b"), window.next(listOf("a", "b"), 30_100))
        assertEquals(listOf("a"), window.next(listOf("a", "b"), 60_100))
    }

    @Test
    fun blockedFirstWindowDoesNotStarveLaterPendingEvents() {
        val window = EventDeliveryWindow(capacity = 2, retryAfterMillis = 30_000)
        val pending = listOf("a", "b", "c", "d", "e")
        assertEquals(listOf("a", "b"), window.next(pending, 100))
        assertEquals(listOf("c", "d"), window.next(pending, 30_100))
        assertEquals(listOf("e", "a"), window.next(pending, 60_100))
        assertEquals(listOf("b", "c"), window.next(pending, 90_100))
    }

    @Test
    fun freshPriorityEventUsesOneSlotWithoutRemovingDurableBacklog() {
        val window = EventDeliveryWindow(capacity = 2, retryAfterMillis = 30_000)
        assertEquals(listOf("old-a", "old-b"), window.next(listOf("old-a", "old-b"), 100))
        window.makeRoomForPriority("alert")
        assertEquals(listOf("alert"), window.next(listOf("alert", "old-a", "old-b"), 101))
        window.acknowledged("alert")
        assertEquals(listOf("old-a"), window.next(listOf("old-a", "old-b"), 102))
    }

    @Test
    fun freshAlertStillGoesFirstWhenEarlierMessagesExpire() {
        val window = EventDeliveryWindow(capacity = 2, retryAfterMillis = 30_000)
        assertEquals(listOf("old-a", "old-b"), window.next(listOf("old-a", "old-b"), 100))
        window.makeRoomForPriority("alert")
        assertEquals(
            listOf("alert", "old-a"),
            window.next(listOf("alert", "old-a", "old-b"), 30_100, preferFirst = true),
        )
    }

    @Test
    fun failureAndReconnectReleaseInFlightSlots() {
        val window = EventDeliveryWindow(capacity = 1)
        assertEquals(listOf("a"), window.next(listOf("a"), 100))
        window.failed("a")
        assertEquals(listOf("a"), window.next(listOf("a"), 101))
        window.resetForReconnect()
        assertEquals(listOf("a"), window.next(listOf("a"), 102))
    }

    @Test
    fun removedAndDuplicateIdsDoNotBlockOrDuplicateDelivery() {
        val window = EventDeliveryWindow(capacity = 2)
        assertEquals(listOf("a", "b"), window.next(listOf("a", "a", "b"), 100))
        assertEquals(listOf("c", "d"), window.next(listOf("c", "c", "d"), 101))
    }
}
