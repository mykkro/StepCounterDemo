package com.example.stepcounterdemo.tracking

/** Sensor source recorded in prefs so an anchor from another source (hardware vs fake totals) is never reused. */
object TrackingSource {
    const val KEY = "tracking_source"
    const val FAKE = "fake"
    const val HARDWARE = "hardware"

    /** True when the stored source is missing or differs from [current]: the old anchor is meaningless. */
    fun shouldResetAnchor(stored: String?, current: String): Boolean = stored != current
}
