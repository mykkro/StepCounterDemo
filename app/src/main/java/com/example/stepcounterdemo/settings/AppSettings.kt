package com.example.stepcounterdemo.settings

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class AppSettings(private val prefs: SharedPreferences) {

    private val _goal = MutableStateFlow(readGoal())

    /** Daily step goal, or null when the goal is switched off. */
    val goal: StateFlow<Int?> = _goal

    val goalValue: Int get() = prefs.getInt(KEY_GOAL_VALUE, DEFAULT_GOAL)

    fun setGoal(enabled: Boolean, value: Int) {
        prefs.edit()
            .putBoolean(KEY_GOAL_ENABLED, enabled)
            .putInt(KEY_GOAL_VALUE, value.coerceIn(MIN_GOAL, MAX_GOAL))
            .apply()
        _goal.value = readGoal()
    }

    private fun readGoal(): Int? = if (prefs.getBoolean(KEY_GOAL_ENABLED, false)) goalValue else null

    companion object {
        const val DEFAULT_GOAL = 10_000
        const val MIN_GOAL = 100
        const val MAX_GOAL = 100_000
        private const val KEY_GOAL_ENABLED = "goal_enabled"
        private const val KEY_GOAL_VALUE = "goal_value"
    }
}
