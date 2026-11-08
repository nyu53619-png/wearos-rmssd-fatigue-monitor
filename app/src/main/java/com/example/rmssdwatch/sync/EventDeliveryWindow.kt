package com.example.rmssdwatch.sync

/** In-memory transport window; the durable event list remains in [EventOutbox]. */
class EventDeliveryWindow(
    private val capacity: Int = 20,
    private val retryAfterMillis: Long = 30_000L,
) {
    init {
        require(capacity > 0)
        require(retryAfterMillis > 0L)
    }

    private val inFlight = mutableMapOf<String, Long>()
    private var nextRetryIndex = 0

    fun next(pendingIds: List<String>, nowMillis: Long, preferFirst: Boolean = false): List<String> {
        val orderedIds = pendingIds.distinct()
        if (orderedIds.isEmpty()) {
            inFlight.clear()
            nextRetryIndex = 0
            return emptyList()
        }
        val pending = orderedIds.toSet()
        inFlight.keys.retainAll(pending)
        val expired = inFlight.entries.removeAll { nowMillis - it.value >= retryAfterMillis }
        val start = if (expired && !preferFirst) nextRetryIndex % orderedIds.size else 0
        val selected = (orderedIds.indices).asSequence()
            .map { orderedIds[(start + it) % orderedIds.size] }
            .filter { it !in inFlight }
            .take((capacity - inFlight.size).coerceAtLeast(0))
            .toList()
        if (selected.isNotEmpty()) {
            nextRetryIndex = (orderedIds.indexOf(selected.last()) + 1) % orderedIds.size
            selected.forEach { inFlight[it] = nowMillis }
        }
        return selected
    }

    fun acknowledged(id: String) {
        inFlight.remove(id)
    }

    fun failed(id: String) {
        inFlight.remove(id)
    }

    /** Free one transport slot for a fresh alert; the displaced event stays durable in the outbox. */
    fun makeRoomForPriority(id: String) {
        if (id in inFlight || inFlight.size < capacity) return
        val oldest = inFlight.minByOrNull { it.value } ?: return
        inFlight.remove(oldest.key)
    }

    fun resetForReconnect() {
        inFlight.clear()
        nextRetryIndex = 0
    }
}
