package com.elymbot.android.plugins.qq

import java.util.LinkedHashMap

/** Bounded in-memory duplicate guard; live receipts can supersede context-only backfill receipts. */
internal class QqEventDeduplicator(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val completed = LinkedHashMap<String, OneBotInboundSource>(16, 0.75f, true)
    private val inFlight = mutableMapOf<String, Reservation>()

    init {
        require(capacity > 0)
    }

    fun reserve(
        eventKey: String,
        source: OneBotInboundSource = OneBotInboundSource.LIVE,
    ): ReservationResult = synchronized(lock) {
        if (eventKey.isBlank()) return@synchronized ReservationResult.Invalid
        when (completed[eventKey]) {
            OneBotInboundSource.LIVE -> return@synchronized ReservationResult.Duplicate
            OneBotInboundSource.BACKFILL -> {
                if (source == OneBotInboundSource.BACKFILL) return@synchronized ReservationResult.Duplicate
                completed.remove(eventKey)
            }
            null -> Unit
        }
        val existing = inFlight[eventKey]
        if (existing != null &&
            !(existing.source == OneBotInboundSource.BACKFILL && source == OneBotInboundSource.LIVE)
        ) {
            return@synchronized ReservationResult.Duplicate
        }
        Reservation(eventKey, source).also { reservation -> inFlight[eventKey] = reservation }
            .let(ReservationResult::Reserved)
    }

    private fun finish(reservation: Reservation, accepted: Boolean) = synchronized(lock) {
        if (inFlight[reservation.eventKey] !== reservation) return@synchronized
        inFlight.remove(reservation.eventKey)
        if (!accepted) return@synchronized

        completed[reservation.eventKey] = reservation.source
        while (completed.size > capacity) {
            val oldest = completed.entries.iterator()
            if (oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            }
        }
    }

    internal sealed interface ReservationResult {
        data class Reserved(val reservation: QqEventDeduplicator.Reservation) : ReservationResult

        data object Duplicate : ReservationResult

        data object Invalid : ReservationResult
    }

    internal inner class Reservation internal constructor(
        internal val eventKey: String,
        internal val source: OneBotInboundSource,
    ) {
        private var finished = false

        fun complete() = finish(accepted = true)

        fun release() = finish(accepted = false)

        private fun finish(accepted: Boolean) {
            synchronized(this) {
                if (finished) return
                finished = true
            }
            this@QqEventDeduplicator.finish(this, accepted)
        }
    }

    private companion object {
        const val DEFAULT_CAPACITY = 4_096
    }
}
