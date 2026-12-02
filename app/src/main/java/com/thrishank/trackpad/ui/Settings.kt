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
    var keySounds = true
        private set

    /** Names of [KeyboardView.MediaKey]s shown on the keyboard (all by default). */
    var mediaKeys: Set<String>
        get() = prefs.getStringSet("mediaKeys", null)?.toSet()
            ?: KeyboardView.MediaKey.entries.map { it.name }.toSet()
        set(value) { prefs.edit().putStringSet("mediaKeys", value).apply() }

    init {
        load()
    }

    private fun load() {
        config.pointerDpi = prefs.getFloat("pointerDpi", 600f)
        config.scrollSpeed = prefs.getFloat("scrollSpeed", 1.0f)
        config.invertScroll = prefs.getBoolean("invertScroll", false)
        config.invertHorizontalScroll = prefs.getBoolean("invertHorizontalScroll", false)
        config.tapToClick = prefs.getBoolean("tapToClick", true)
        config.tapToDrag = prefs.getBoolean("tapToDrag", true)
        config.threeFingerDrag = prefs.getBoolean("threeFingerDrag", false)
        config.momentumScroll = prefs.getBoolean("momentumScroll", true)
        haptics = prefs.getBoolean("haptics", true)
        showTouches = prefs.getBoolean("showTouches", true)
        keySounds = prefs.getBoolean("keySounds", true)
    }

    /** Saved computer type for a host (by Bluetooth address), or null if never chosen. */
    fun hostOs(address: String): com.thrishank.trackpad.gesture.HostOs? =
        prefs.getString("host_os_$address", null)?.let { name ->
            com.thrishank.trackpad.gesture.HostOs.entries.firstOrNull { it.name == name }
        }

    fun setHostOs(address: String, os: com.thrishank.trackpad.gesture.HostOs) {
        prefs.edit().putString("host_os_$address", os.name).apply()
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
        "keySounds" -> keySounds
        else -> false
    }
}
