package wm.damage.core.util

/**
 * The clock a shell reads: [millis] for times that are compared, stored and written (the epoch's milliseconds, as
 * `System.currentTimeMillis`), [nanos] for durations (as `System.nanoTime`: only differences mean anything). One per
 * shell; the hosts use [SystemTime]. A test rig passes a clock its scheduler steps, so every time the shell reads is that
 * scheduler's (the rig's waits, its transport and its model read the same one).
 */
interface TimeBase {
    fun millis(): Long
    fun nanos(): Long
}

/** The system's clocks. */
object SystemTime : TimeBase {
    override fun millis(): Long = System.currentTimeMillis()
    override fun nanos(): Long = System.nanoTime()
}
