package com.cfmoto.carwithin

internal data class GpsCallbackRecord(val sequence: Long, val observationId: Long,
    val fixNanos: Long, val arrivalNanos: Long, val interactive: Boolean,
    val accuracy: Float?, val provider: String?, val mock: Boolean,
    val rejection: GpsRejectionReason?, val navigationSession: Long,
    val realDispatch: Boolean, val wakeHeld: Boolean)
internal class GpsCallbackHistory {
    private val records = java.util.ArrayDeque<GpsCallbackRecord>()
    var overwritten = 0L; private set
    fun add(record: GpsCallbackRecord) {
        if (records.size == 600) { records.removeFirst(); overwritten++ }
        records.addLast(record)
    }
    fun snapshot(): List<GpsCallbackRecord> = records.toList()
}
