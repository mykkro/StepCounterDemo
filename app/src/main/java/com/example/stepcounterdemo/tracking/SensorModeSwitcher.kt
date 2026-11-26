package com.example.stepcounterdemo.tracking

/**
 * Decides sensor (re)registration so a mode switch waits for the batch flush to be delivered.
 * Not thread-safe: call from a single thread (the service uses the main thread).
 */
class SensorModeSwitcher(private val ops: Ops) {

    interface Ops {
        fun register(live: Boolean)
        fun unregister()
        fun flush(): Boolean // false when flush is unsupported
        fun scheduleTimeout() // fallback if onFlushCompleted never arrives
        fun cancelTimeout()
    }

    /** null = not registered. */
    var registeredLive: Boolean? = null
        private set
    private var pendingLive: Boolean? = null

    fun request(live: Boolean) {
        when (registeredLive) {
            null -> {
                ops.register(live)
                registeredLive = live
                if (live) ops.flush()
            }
            live -> {
                // Already in the requested mode; this also supersedes any pending switch away from it.
                if (pendingLive != null) {
                    pendingLive = null
                    ops.cancelTimeout()
                }
                if (live) ops.flush()
            }
            else -> {
                val firstPending = pendingLive == null
                pendingLive = live
                if (!ops.flush()) {
                    applyPending()
                } else if (firstPending) {
                    ops.scheduleTimeout()
                }
            }
        }
    }

    fun onFlushCompleted() = applyPending()

    fun onTimeout() = applyPending()

    private fun applyPending() {
        val live = pendingLive ?: return
        pendingLive = null
        ops.cancelTimeout()
        ops.unregister()
        ops.register(live)
        registeredLive = live
        if (live) ops.flush() // pick up anything batched during the switch
    }
}
