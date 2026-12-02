package com.thrishank.trackpad.ui

import android.content.Context
import com.thrishank.trackpad.gesture.TrackpadConfig

/** Persists [TrackpadConfig] (plus UI-only options) in SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val config = TrackpadConfig()
    var haptics = true
        private set
    var showTouches = true
        private set

    init {
        load()
    }

    private fun load() {
        config.pointerSpeed = prefs.getFloat("pointerSpeed", 1.0f)
        config.scrollSpeed = prefs.getFloat("scrollSpeed", 1.0f)
        config.invertScroll = prefs.getBoolean("invertScroll", false)
        config.invertHorizontalScroll = prefs.getBoolean("invertHorizontalScroll", false)
        config.tapToClick = prefs.getBoolean("tapToClick", true)
        config.tapToDrag = prefs.getBoolean("tapToDrag", true)
        config.threeFingerDrag = prefs.getBoolean("threeFingerDrag", false)
        config.momentumScroll = prefs.getBoolean("momentumScroll", true)
        haptics = prefs.getBoolean("haptics", true)
        showTouches = prefs.getBoolean("showTouches", true)
    }

    fun setFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
        load()
    }

    fun setBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        load()
    }

    fun getBoolean(key: String) = when (key) {
        "invertScroll" -> config.invertScroll
        "invertHorizontalScroll" -> config.invertHorizontalScroll
        "tapToClick" -> config.tapToClick
        "tapToDrag" -> config.tapToDrag
        "threeFingerDrag" -> config.threeFingerDrag
        "momentumScroll" -> config.momentumScroll
        "haptics" -> haptics
        "showTouches" -> showTouches
        else -> false
    }
}
